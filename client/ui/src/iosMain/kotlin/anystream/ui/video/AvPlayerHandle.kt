/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Affero General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Affero General Public License for more details.
 *
 * You should have received a copy of the GNU Affero General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
package anystream.ui.video

import anystream.client.AnyStreamClient
import anystream.client.LeaveAction
import anystream.client.downloads.Downloads
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.presentation.music.fade
import anystream.ui.util.MobileData
import anystream.ui.util.findSupportedLeaveActions
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.*
import platform.AVFoundation.AVMediaCharacteristicLegible
import platform.AVFoundation.loadMediaSelectionGroupForMediaCharacteristic
import platform.AVFoundation.selectMediaOption
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.*
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Leaves some room, as the measured bandwidth changes. */
private const val BANDWIDTH_SHARE = 0.7

/** In milliseconds, short because the start waits for it. */
private const val STATUS_INTERVAL = 50L

/** How long the position may advance without picture or sound. */
private val CONFIRMATION_TIMEOUT = 5.seconds

/** How long sound may not advance, although the player says that it plays. */
private val STUCK_TIMEOUT = 5.seconds

/**
 * @param isMusic then there is no screen for it, so it always continues without one.
 * @param isBook which is also played like music.
 */
class AvPlayerHandle(
    client: AnyStreamClient,
    downloads: Downloads? = null,
    internal val isMusic: Boolean = false,
    internal val isBook: Boolean = false,
    mobileData: MobileData? = null,
) : BasePlayerHandle(client, Dispatchers.Main, downloads, mobileData) {
    /** Another one after two tracks were heard together. */
    var player: AVPlayer = createPlayer()
        private set

    internal override val audioFeed by lazy { if (isMusic) MusicTap { player.currentItem } else null }

    /** Only a queue can play tracks without a gap. */
    private fun createPlayer(): AVPlayer =
        (if (isMusic && !isBook) AVQueuePlayer(items = emptyList<AVPlayerItem>()) else AVPlayer()).apply {
            // Play the default tracks, not those in the language of the device.
            appliesMediaSelectionCriteriaAutomatically = false
            // A queue would drop the last item.
            actionAtItemEnd = AVPlayerActionAtItemEndPause
        }

    /** Shows the picture, it is moved into the view that is on the screen. */
    val playerLayer: AVPlayerLayer = AVPlayerLayer.playerLayerWithPlayer(player)

    override val recovers: Boolean get() = isMusic

    // The position in a book must not get lost.
    override val playsWithoutConnection: Boolean get() = isMusic && !isBook

    override val failureMessage: String get() = findFailureMessage(isMusic, isBook)

    internal val isAppVisible = MutableStateFlow(true)

    // The small window has buttons of its own, which have to be noticed.
    override val isSeen: Flow<Boolean>
        get() = combine(isAppVisible, isInPictureInPicture) { isAppVisible, isInPictureInPicture -> isAppVisible || isInPictureInPicture }

    override val isInPictureInPicture = MutableStateFlow(false)
    override val isInBackground = MutableStateFlow(false)

    /** The settings can't be opened while the player exists. */
    internal val leaveAction = if (isMusic) {
        LeaveAction.SOUND
    } else {
        client.playbackPreferences.findLeaveAction(findSupportedLeaveActions())
    }

    internal val system = AvPlayerSystem(this, scope, client.images::headersFor)

    private var updateStateJob: Job? = null

    /** The media is at its start position. */
    private var canStart = false

    private var pendingSeek: Any? = null

    private val end = EndDetector()

    /** Waits behind the current item in [player], or in [nextPlayer]. */
    private var nextItem: AVPlayerItem? = null
    private var nextSource: PlaybackSource? = null

    /** Only for a crossfade. */
    private var nextPlayer: AVPlayer? = null
    private var fadingPlayer: AVPlayer? = null
    private var fadeJob: Job? = null

    /** What was measured while the last stream was loaded. */
    private var measuredBandwidth: Double? = null

    override fun play() {
        emitPlayWhenReady(true)
        if (canStart) startPlayer()
    }

    private fun startPlayer() {
        system.activateAudio()
        // Also starts it.
        player.rate = appliedSpeed
    }

    override fun pause() {
        system.cancelResume()
        pauseForInterruption()
    }

    /** The system tells when it can continue. */
    internal fun pauseForInterruption() {
        emitPlayWhenReady(false)
        endFade()
        player.pause()
    }

    override val position: Duration
        get() = CMTimeGetSeconds(player.currentTime()).takeIf { canStart && pendingSeek == null && it.isFinite() }?.seconds
            ?: progressFlow.value

    /** A paused player doesn't tell that it still loads. */
    override val isReady: Boolean
        get() = super.isReady &&
            pendingSeek == null &&
            (end.hasEnded || player.currentItem?.run { playbackLikelyToKeepUp || playbackBufferFull } == true)

    override fun seekTo(position: Duration) = seekTo(position, isExact = false)

    override fun seekExactlyTo(position: Duration) = seekTo(position, isExact = true)

    private fun seekTo(
        position: Duration,
        isExact: Boolean,
    ) {
        // The player wouldn't report the end a second time.
        if (end.staysAtEnd(position, durationFlow.value)) return
        endFade()
        val seek = Any()
        pendingSeek = seek
        end.reset()
        val onDone = { _: Boolean ->
            scope.launch { if (pendingSeek === seek) pendingSeek = null }
            Unit
        }
        if (isExact) {
            val zero = kCMTimeZero.readValue()
            player.seekToTime(position.toCMTime(), zero, zero, onDone)
        } else {
            player.seekToTime(position.toCMTime(), onDone)
        }
        emitProgress(position)
        system.updatePosition()
    }

    override fun skipTime(time: Duration) {
        seekTo((progressFlow.value + time).coerceAtLeast(ZERO))
    }

    override fun applySpeed(speed: Float) {
        // It would start a paused player.
        if (player.rate != 0f) player.rate = speed
        system.updatePosition()
    }

    override fun setNowPlaying(nowPlaying: PlayerHandle.NowPlaying?) = system.setNowPlaying(nowPlaying)

    override suspend fun capabilities() = findAvPlayerCapabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        pendingSeek = null
        end.reset()
        var item = openItem(source.masterUrl ?: source.url, source, startPosition)
        if (source.masterUrl != null && item.status == AVPlayerItemStatusFailed) {
            println("[player] the stream can't be played with subtitles: ${item.error}")
            item = openItem(source.url, source, startPosition)
        }
        if (item.status == AVPlayerItemStatusReadyToPlay) {
            if (source.method == PlaybackMethod.DIRECT && !source.canPlay(item.playerTracks())) {
                println("[player] the file has tracks that can't be played")
                return fail(isUnplayable = true)
            }
            item.disableExtraAudio(source)
            if (source.method == PlaybackMethod.DIRECT) item.hideEmbeddedSubtitles()
            // Another exact seek could load everything again.
            if (startPosition > ZERO && !isNear(startPosition, item.currentTime())) item.seekToStart(startPosition)
        }
        startItem(source, item)
    }

    private fun AVPlayerItem.disableExtraAudio(source: PlaybackSource) {
        source.findExtraAudio(playerTracks()).forEach { index -> (tracks[index] as AVPlayerItemTrack).enabled = false }
    }

    private fun startItem(
        source: PlaybackSource,
        item: AVPlayerItem,
    ) {
        canStart = true
        if (playWhenReadyFlow.value) startPlayer()
        updateStateJob = scope.launch {
            val center = NSNotificationCenter.defaultCenter
            val endObserver = center.addObserverForName(
                name = AVPlayerItemDidPlayToEndTimeNotification,
                `object` = item,
                queue = NSOperationQueue.mainQueue,
            ) {
                if (!source.hasVideo && pendingSeek == null && hasEndedAtStart(progressFlow.value, durationFlow.value)) {
                    println("[player] nothing in the file can be played")
                    updateStateJob?.cancel()
                    fail(isUnplayable = true)
                    return@addObserverForName
                }
                val isQueued = nextItem != null && nextPlayer == null
                if (isQueued && pendingSeek == null) startQueuedItem() else end.onEnd(isSeeking = pendingSeek != null)
                requestUpdate()
            }
            val failureObserver = center.addObserverForName(
                name = AVPlayerItemFailedToPlayToEndTimeNotification,
                `object` = item,
                queue = NSOperationQueue.mainQueue,
            ) { notification ->
                val error = notification?.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey)
                println("[player] playback stopped early: $error")
                // The next attempt would stay paused if this looked like a pause of the system.
                updateStateJob?.cancel()
                fail(isUnplayable = error is NSError && error.isUnplayable())
            }
            try {
                launch { showStreamedSubtitles(source, item) }
                launch {
                    while (!confirmWhenPlaying(source, item)) {
                        isInBackground.first { !it }
                        checkPlaybackAgain()
                    }
                }
                updateState(item)
            } finally {
                center.removeObserver(endObserver)
                center.removeObserver(failureObserver)
            }
        }
    }

    /** Returns once it is known whether [url] can be played, which is one of the [source]. */
    private suspend fun openItem(
        url: String,
        source: PlaybackSource,
        startPosition: Duration,
    ): AVPlayerItem {
        val item = createItem(url)
        // Otherwise streams are loaded from their beginning first. It can't tell when it is done before the item is ready.
        if (startPosition > ZERO) {
            val zero = kCMTimeZero.readValue()
            item.seekToTime(startPosition.toCMTime(), zero, zero, completionHandler = null)
        }
        // The server lists the quality first that it has prepared.
        if (source.adaptsQuality) item.startsOnFirstEligibleVariant = true
        player.replaceCurrentItemWithPlayerItem(item)
        item.awaitStatus()
        return item
    }

    private fun createItem(url: String) = AVPlayerItem.playerItemWithURL(checkNotNull(NSURL.URLWithString(url)))

    private suspend fun AVPlayerItem.awaitStatus() {
        while (status == AVPlayerItemStatusUnknown) {
            delay(STATUS_INTERVAL)
        }
    }

    override val canPrepareNext: Boolean get() = isMusic

    override fun applyLoudness(loudness: Float) {
        if (fadingPlayer == null) player.volume = loudness
    }

    override suspend fun prepareNextMedia(
        source: PlaybackSource,
        crossfade: Duration,
    ): Boolean {
        val item = createItem(source.url)
        nextSource = source
        nextItem = item
        if (crossfade > ZERO) {
            nextPlayer = createPlayer().apply { replaceCurrentItemWithPlayerItem(item) }
            item.awaitStatus()
            return item.status == AVPlayerItemStatusReadyToPlay
        }
        val queue = player as? AVQueuePlayer ?: return false
        if (!queue.canInsertItem(item, afterItem = null)) return false
        queue.insertItem(item, afterItem = null)
        queue.actionAtItemEnd = AVPlayerActionAtItemEndAdvance
        return true
    }

    /** The player goes on to it by itself. */
    private fun startQueuedItem() {
        val source = nextSource ?: return
        val item = nextItem ?: return
        advanceTo(source, item)
    }

    private fun advanceTo(
        source: PlaybackSource,
        item: AVPlayerItem,
    ) {
        updateStateJob?.cancel()
        nextSource = null
        nextItem = null
        pendingSeek = null
        end.reset()
        advanceToNext()
        if (item.status == AVPlayerItemStatusReadyToPlay) item.disableExtraAudio(source)
        startItem(source, item)
    }

    override fun startNextMedia(crossfade: Duration) {
        val source = nextSource ?: return
        val item = nextItem ?: return
        val newPlayer = nextPlayer ?: return
        endFade()
        nextPlayer = null
        val oldPlayer = player
        val oldLoudness = loudness
        fadingPlayer = oldPlayer
        player = newPlayer
        newPlayer.volume = 0f
        advanceTo(source, item)
        fadeJob = scope.launch {
            fade(crossfade) { outgoing, incoming ->
                oldPlayer.volume = oldLoudness * outgoing
                newPlayer.volume = loudness * incoming
            }
            endFade()
        }
    }

    /** Only the current track is heard from now on. */
    private fun endFade() {
        val oldPlayer = fadingPlayer ?: return
        fadingPlayer = null
        oldPlayer.stop()
        player.volume = loudness
        fadeJob?.cancel()
    }

    private fun AVPlayer.stop() {
        pause()
        replaceCurrentItemWithPlayerItem(null)
    }

    override fun dropNextMedia() {
        val item = nextItem ?: return
        nextItem = null
        nextSource = null
        nextPlayer?.stop()
        if (nextPlayer == null) {
            player.actionAtItemEnd = AVPlayerActionAtItemEndPause
            // An empty queue would wait instead of telling that it has ended.
            if (player.currentItem == item) player.pause()
            (player as? AVQueuePlayer)?.removeItem(item)
        }
        nextPlayer = null
    }

    /** They are drawn over the picture, like those of HLS streams. */
    private fun AVPlayerItem.hideEmbeddedSubtitles() {
        scope.launch { findSubtitles()?.let { selectMediaOption(null, inMediaSelectionGroup = it) } }
    }

    private suspend fun AVPlayerItem.findSubtitles(): AVMediaSelectionGroup? =
        suspendCancellableCoroutine { continuation ->
            asset.loadMediaSelectionGroupForMediaCharacteristic(AVMediaCharacteristicLegible) { group, _ -> continuation.resume(group) }
        }

    /** Nothing is drawn over the picture on a TV and in the small window. */
    private suspend fun showStreamedSubtitles(
        source: PlaybackSource,
        item: AVPlayerItem,
    ) {
        if (source.masterUrl == null) return
        // The stream was opened without them if it's null.
        val group = item.findSubtitles() ?: return
        try {
            combine(isOnOtherDevice, isInPictureInPicture, tracksFlow) { isOnOtherDevice, isInPictureInPicture, tracks ->
                if (isOnOtherDevice || isInPictureInPicture) source.streamedSubtitleIndex(tracks.subtitleTrack) else null
            }.distinctUntilChanged().collect { index ->
                val option = index?.let(group.options::getOrNull) as AVMediaSelectionOption?
                item.selectMediaOption(option, inMediaSelectionGroup = group)
                showsSubtitles.value = option != null
            }
        } finally {
            showsSubtitles.value = false
        }
    }

    private suspend fun AVPlayerItem.seekToStart(position: Duration) {
        val time = position.toCMTime()
        val zero = kCMTimeZero.readValue()
        suspendCancellableCoroutine { continuation ->
            seekToTime(time, zero, zero) { continuation.resume(Unit) }
        }
    }

    /**
     * AVPlayer reports no error when it plays without picture or sound.
     *
     * @return false when the picture could not be checked in the background.
     */
    private suspend fun confirmWhenPlaying(
        source: PlaybackSource,
        item: AVPlayerItem,
    ): Boolean {
        val videoOutput = AVPlayerItemVideoOutput(pixelBufferAttributes = null)
        item.addOutput(videoOutput)
        try {
            var lastPosition = CMTimeGetSeconds(item.currentTime())
            var playedTime = ZERO
            var stuckTime = ZERO
            while (playedTime < CONFIRMATION_TIMEOUT && stuckTime < STUCK_TIMEOUT) {
                playWhenReadyFlow.first { it }
                delay(PLAYER_STATE_UPDATE_INTERVAL)
                val position = CMTimeGetSeconds(item.currentTime())
                val claimsToPlay = player.timeControlStatus == AVPlayerTimeControlStatusPlaying
                val isPlaying = claimsToPlay && position > lastPosition
                val isStuck = claimsToPlay && !isPlaying && !source.hasVideo && pendingSeek == null && !player.externalPlaybackActive
                stuckTime = if (isStuck) stuckTime + PLAYER_STATE_UPDATE_INTERVAL.milliseconds else ZERO
                lastPosition = position
                if (!isPlaying) continue
                playedTime += PLAYER_STATE_UPDATE_INTERVAL.milliseconds
                // AirPlay shows the picture on another device.
                val hasPicture = !source.hasVideo ||
                    player.externalPlaybackActive ||
                    videoOutput.hasNewPixelBufferForItemTime(item.currentTime())
                if ((hasPicture || isInBackground.value) && source.canPlay(item.playerTracks())) {
                    confirmPlayback()
                    return hasPicture
                }
            }
        } finally {
            item.removeOutput(videoOutput)
        }
        println("[player] playback has no picture or no sound")
        fail(isUnplayable = true)
        return true
    }

    private fun AVPlayerItem.playerTracks() =
        tracks.filterIsInstance<AVPlayerItemTrack>().map { track ->
            PlayerTrack(
                mediaType = track.assetTrack?.mediaType,
                isPlaying = track.enabled && track.assetTrack?.playable == true,
            )
        }

    private suspend fun updateState(item: AVPlayerItem) {
        val systemPause = SystemPauseDetector()
        while (true) {
            // The end of the old item isn't always reported after a seek.
            if (nextPlayer == null && nextItem != null && player.currentItem == nextItem) return startQueuedItem()
            // Not earlier, or the queue could stop before it goes on to this item.
            if (nextItem == null && player.currentItem == item) player.actionAtItemEnd = AVPlayerActionAtItemEndPause
            isOnOtherDevice.value = player.externalPlaybackActive
            if (item.status == AVPlayerItemStatusFailed) {
                println("[player] playback failed: ${item.error}")
                fail(isUnplayable = item.error?.isUnplayable() == true)
                return
            }
            val progress = CMTimeGetSeconds(item.currentTime()).takeIf(Double::isFinite)?.seconds
            // The duration is not a number until it is known.
            val duration = CMTimeGetSeconds(item.duration).takeIf(Double::isFinite)?.seconds
            // The old position is reported until a seek completes.
            if (pendingSeek == null && progress != null) {
                end.onPosition(progress)
                emitProgress(progress)
            }
            duration?.let(::emitDuration)
            item.presentationSize.useContents { emitVideoSize(width.toInt(), height.toInt()) }
            emitBufferProgress(item.currentBufferedProgress() ?: ZERO)
            val isStopped = player.timeControlStatus == AVPlayerTimeControlStatusPaused
            // The user can start it again, it doesn't continue by itself.
            if (systemPause.update(isStopped, playWhenReadyFlow.value && !end.hasEnded && pendingSeek == null)) emitPlayWhenReady(false)
            // The small window has its own button, which doesn't know the speed.
            if (isInPictureInPicture.value && !isStopped && !playWhenReadyFlow.value) play()
            emitState(
                when {
                    player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate -> {
                        PlayerHandle.State.BUFFERING
                    }

                    isStopped && end.hasEnded -> {
                        PlayerHandle.State.ENDED
                    }

                    else -> {
                        PlayerHandle.State.READY
                    }
                },
            )
            // It stops a moment after it has told that it is at the end.
            if (end.hasEnded && !isStopped) delay(PLAYER_STATE_UPDATE_INTERVAL) else awaitNextUpdate()
        }
    }

    override fun findBandwidth(): Int? = measuredBandwidth?.let { (it * BANDWIDTH_SHARE).toInt() }

    override fun stopMedia() {
        updateStateJob?.cancel()
        val lastEvent = player.currentItem
            ?.accessLog()
            ?.events
            ?.lastOrNull() as? AVPlayerItemAccessLogEvent
        lastEvent?.observedBitrate?.takeIf { it > 0 }?.let { measuredBandwidth = it }
        canStart = false
        endFade()
        player.stop()
    }

    /** The system has restarted its media services, and nothing that was created before plays again. */
    internal fun replacePlayer() {
        endFade()
        val isShown = playerLayer.player != null
        player = createPlayer()
        playerLayer.player = player.takeIf { isShown }
        reload()
    }

    override fun dispose() {
        super.dispose()
        dropNextMedia()
        stopMedia()
        system.release()
    }

    /**
     * Extract the [Duration] marking the buffered progress for the
     * current playback process.
     */
    fun AVPlayerItem.currentBufferedProgress(): Duration? {
        val progress = CMTimeGetSeconds(currentTime())
        return loadedTimeRanges
            .filterIsInstance<NSValue>()
            .map { value ->
                value.CMTimeRangeValue.useContents {
                    val startSeconds = CMTimeGetSeconds(start.readValue())
                    val durationSeconds = CMTimeGetSeconds(this.duration.readValue())
                    startSeconds..(startSeconds + durationSeconds)
                }
            }.firstOrNull { progress in it }
            ?.endInclusive
            ?.seconds
    }
}
