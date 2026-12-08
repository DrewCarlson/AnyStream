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
import anystream.ui.util.findSupportedLeaveActions
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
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

/** How long the position may advance without picture or sound. */
private val CONFIRMATION_TIMEOUT = 5.seconds

/** @param isMusic then there is no screen for it, so it always continues without one. */
class AvPlayerHandle(
    client: AnyStreamClient,
    downloads: Downloads? = null,
    internal val isMusic: Boolean = false,
) : BasePlayerHandle(client, Dispatchers.Main, downloads) {
    val player = AVPlayer().apply {
        // Play the default tracks, not those in the language of the device.
        appliesMediaSelectionCriteriaAutomatically = false
    }

    /** Shows the picture, it is moved into the view that is on the screen. */
    val playerLayer: AVPlayerLayer = AVPlayerLayer.playerLayerWithPlayer(player)

    override val isInPictureInPicture = MutableStateFlow(false)
    override val isInBackground = MutableStateFlow(false)

    /** The settings can't be opened while the player exists. */
    internal val leaveAction = if (isMusic) {
        LeaveAction.SOUND
    } else {
        client.playbackPreferences.findLeaveAction(findSupportedLeaveActions())
    }

    private val system = AvPlayerSystem(this, scope, client.images::headersFor)

    private var updateStateJob: Job? = null

    /** The media is at its start position. */
    private var canStart = false

    private var pendingSeek: Any? = null

    private val end = EndDetector()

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
        var item = openItem(source.masterUrl ?: source.url, source)
        if (source.masterUrl != null && item.status == AVPlayerItemStatusFailed) {
            println("[player] the stream can't be played with subtitles: ${item.error}")
            item = openItem(source.url, source)
        }
        if (item.status == AVPlayerItemStatusReadyToPlay) {
            if (source.method == PlaybackMethod.DIRECT && !source.canPlay(item.playerTracks())) {
                println("[player] the file has tracks that can't be played")
                return fail(isUnplayable = true)
            }
            source.findExtraAudio(item.playerTracks()).forEach { index ->
                (item.tracks[index] as AVPlayerItemTrack).enabled = false
            }
            if (source.method == PlaybackMethod.DIRECT) item.hideEmbeddedSubtitles()
            if (startPosition > ZERO) item.seekToStart(startPosition)
        }
        canStart = true
        if (playWhenReadyFlow.value) startPlayer()
        updateStateJob = scope.launch {
            val center = NSNotificationCenter.defaultCenter
            val endObserver = center.addObserverForName(
                name = AVPlayerItemDidPlayToEndTimeNotification,
                `object` = item,
                queue = NSOperationQueue.mainQueue,
            ) { end.onEnd(isSeeking = pendingSeek != null) }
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
    ): AVPlayerItem {
        val item = AVPlayerItem.playerItemWithURL(checkNotNull(NSURL.URLWithString(url)))
        // The server lists the quality first that it has prepared.
        if (source.adaptsQuality) item.startsOnFirstEligibleVariant = true
        player.replaceCurrentItemWithPlayerItem(item)
        while (item.status == AVPlayerItemStatusUnknown) {
            delay(PLAYER_STATE_UPDATE_INTERVAL)
        }
        return item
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
            while (playedTime < CONFIRMATION_TIMEOUT) {
                delay(PLAYER_STATE_UPDATE_INTERVAL)
                val position = CMTimeGetSeconds(item.currentTime())
                val isPlaying = player.timeControlStatus == AVPlayerTimeControlStatusPlaying && position > lastPosition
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
            delay(PLAYER_STATE_UPDATE_INTERVAL)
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
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
    }

    override fun dispose() {
        super.dispose()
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
