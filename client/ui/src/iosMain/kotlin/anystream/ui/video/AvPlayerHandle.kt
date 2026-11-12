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
import anystream.models.PlaybackSource
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFoundation.*
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.CoreMedia.kCMTimeZero
import platform.Foundation.*
import kotlin.coroutines.resume
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

class AvPlayerHandle(
    client: AnyStreamClient,
) : BasePlayerHandle(client, Dispatchers.Main) {
    val player = AVPlayer()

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

    override suspend fun capabilities() = avPlayerCapabilities()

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
        if (item.status == AVPlayerItemStatusReadyToPlay && startPosition > ZERO) {
            item.seekToStart(startPosition)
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
                fail()
            }
            try {
                updateState(item)
            } finally {
                center.removeObserver(observer)
            }
        }
    }

    private suspend fun AVPlayerItem.seekToStart(position: Duration) {
        val time = CMTimeMakeWithSeconds(position.toDouble(SECONDS), 1)
        val zero = kCMTimeZero.readValue()
        suspendCancellableCoroutine { continuation ->
            seekToTime(time, zero, zero) { continuation.resume(Unit) }
        }
    }

    private suspend fun updateState(item: AVPlayerItem) {
        while (true) {
            if (item.status == AVPlayerItemStatusFailed) {
                println("[player] playback failed: ${item.error}")
                fail()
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
