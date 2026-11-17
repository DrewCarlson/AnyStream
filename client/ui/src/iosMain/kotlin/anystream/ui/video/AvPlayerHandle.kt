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
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.*
import platform.AVFoundation.AVMediaCharacteristicLegible
import platform.AVFoundation.loadMediaSelectionGroupForMediaCharacteristic
import platform.AVFoundation.selectMediaOption
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.*
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** How long the position may advance without picture or sound. */
private val CONFIRMATION_TIMEOUT = 5.seconds

class AvPlayerHandle(
    client: AnyStreamClient,
) : BasePlayerHandle(client, Dispatchers.Main) {
    val player = AVPlayer().apply {
        // Play the default tracks, not those in the language of the device.
        appliesMediaSelectionCriteriaAutomatically = false
    }

    private var updateStateJob: Job? = null

    override fun play() {
        emitPlayWhenReady(true)
        player.play()
    }

    private var pendingSeek: Any? = null

    override fun pause() {
        emitPlayWhenReady(false)
        player.pause()
    }

    override fun seekTo(position: Duration) {
        val seek = Any()
        pendingSeek = seek
        player.seekToTime(CMTimeMakeWithSeconds(position.toDouble(SECONDS), 1)) {
            scope.launch { if (pendingSeek === seek) pendingSeek = null }
        }
        emitProgress(position)
    }

    override fun skipTime(time: Duration) {
        seekTo((progressFlow.value + time).coerceAtLeast(ZERO))
    }

    override suspend fun capabilities() = findAvPlayerCapabilities()

    override suspend fun openMedia(
        source: PlaybackSource,
        startPosition: Duration,
    ) {
        val item = AVPlayerItem.playerItemWithURL(checkNotNull(NSURL.URLWithString(source.url)))
        pendingSeek = null
        player.replaceCurrentItemWithPlayerItem(item)
        while (item.status == AVPlayerItemStatusUnknown) {
            delay(PLAYER_STATE_UPDATE_INTERVAL)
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
        if (playWhenReadyFlow.value) {
            player.play()
        }
        updateStateJob = scope.launch {
            val center = NSNotificationCenter.defaultCenter
            val observer = center.addObserverForName(
                name = AVPlayerItemFailedToPlayToEndTimeNotification,
                `object` = item,
                queue = NSOperationQueue.mainQueue,
            ) { notification ->
                val error = notification?.userInfo?.get(AVPlayerItemFailedToPlayToEndTimeErrorKey)
                println("[player] playback stopped early: $error")
                fail(isUnplayable = error is NSError && error.isUnplayable())
            }
            try {
                launch { confirmWhenPlaying(source, item) }
                updateState(item)
            } finally {
                center.removeObserver(observer)
            }
        }
    }

    /** They are drawn over the picture, like those of HLS streams. */
    private fun AVPlayerItem.hideEmbeddedSubtitles() {
        asset.loadMediaSelectionGroupForMediaCharacteristic(AVMediaCharacteristicLegible) { group, _ ->
            group?.let { scope.launch { selectMediaOption(null, inMediaSelectionGroup = it) } }
        }
    }

    private suspend fun AVPlayerItem.seekToStart(position: Duration) {
        val time = CMTimeMakeWithSeconds(position.toDouble(SECONDS), 1)
        val zero = kCMTimeZero.readValue()
        suspendCancellableCoroutine { continuation ->
            seekToTime(time, zero, zero) { continuation.resume(Unit) }
        }
    }

    /** AVPlayer reports no error when it plays without picture or sound. */
    private suspend fun confirmWhenPlaying(
        source: PlaybackSource,
        item: AVPlayerItem,
    ) {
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
                if (hasPicture && source.canPlay(item.playerTracks())) return confirmPlayback()
            }
        } finally {
            item.removeOutput(videoOutput)
        }
        println("[player] playback has no picture or no sound")
        fail(isUnplayable = true)
    }

    private fun AVPlayerItem.playerTracks() =
        tracks.filterIsInstance<AVPlayerItemTrack>().map { track ->
            PlayerTrack(
                mediaType = track.assetTrack?.mediaType,
                isPlaying = track.enabled && track.assetTrack?.playable == true,
            )
        }

    private suspend fun updateState(item: AVPlayerItem) {
        while (true) {
            if (item.status == AVPlayerItemStatusFailed) {
                println("[player] playback failed: ${item.error}")
                fail(isUnplayable = item.error?.isUnplayable() == true)
                return
            }
            val progress = CMTimeGetSeconds(item.currentTime()).takeIf(Double::isFinite)?.seconds
            // The duration is not a number until it is known.
            val duration = CMTimeGetSeconds(item.duration).takeIf(Double::isFinite)?.seconds
            // The old position is reported until a seek completes.
            if (pendingSeek == null) progress?.let(::emitProgress)
            duration?.let(::emitDuration)
            emitBufferProgress(item.currentBufferedProgress() ?: ZERO)
            val isStopped = player.timeControlStatus == AVPlayerTimeControlStatusPaused
            val isAtEnd = progress != null && duration != null && progress >= duration - 1.seconds
            emitState(
                when {
                    player.timeControlStatus == AVPlayerTimeControlStatusWaitingToPlayAtSpecifiedRate -> {
                        PlayerHandle.State.BUFFERING
                    }

                    isStopped && playWhenReadyFlow.value && isAtEnd -> {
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

    override fun stopMedia() {
        updateStateJob?.cancel()
        player.pause()
        player.replaceCurrentItemWithPlayerItem(null)
    }

    override fun dispose() {
        super.dispose()
        stopMedia()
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
