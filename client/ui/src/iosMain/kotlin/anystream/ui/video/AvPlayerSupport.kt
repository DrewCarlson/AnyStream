/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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

import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import kotlinx.cinterop.CValue
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFoundation.*
import platform.CoreMedia.CMTime
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMakeWithSeconds
import platform.Foundation.NSError
import platform.Foundation.NSOSStatusErrorDomain
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSUnderlyingErrorKey
import platform.VideoToolbox.kVTCouldNotFindVideoDecoderErr
import platform.VideoToolbox.kVTVideoDecoderBadDataErr
import platform.VideoToolbox.kVTVideoDecoderMalfunctionErr
import platform.VideoToolbox.kVTVideoDecoderUnsupportedDataFormatErr
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

private val FORMAT_ERRORS = setOf(
    AVErrorDecodeFailed,
    AVErrorInvalidSourceMedia,
    AVErrorFileFormatNotRecognized,
    AVErrorFileFailedToParse,
    AVErrorDecoderNotFound,
    AVErrorOperationNotSupportedForAsset,
    AVErrorIncompatibleAsset,
    AVErrorFailedToParse,
    AVErrorUndecodableMediaData,
    AVErrorFormatUnsupported,
)

private val DECODER_ERRORS = setOf(
    kVTCouldNotFindVideoDecoderErr,
    kVTVideoDecoderBadDataErr,
    kVTVideoDecoderUnsupportedDataFormatErr,
    kVTVideoDecoderMalfunctionErr,
).map { it.toLong() }

/** AVPlayer leaves out some tracks that it doesn't support. */
internal data class PlayerTrack(
    val mediaType: String?,
    val isPlaying: Boolean,
)

/** Whether [tracks] contain everything that has to be seen and heard. */
internal fun PlaybackSource.canPlay(tracks: List<PlayerTrack>): Boolean {
    val video = tracks.filter { it.mediaType == AVMediaTypeVideo }
    val audio = tracks.filter { it.mediaType == AVMediaTypeAudio }
    val position = audioTrack.takeIf { method == PlaybackMethod.DIRECT }
    val expectedAudio = if (position == null) audio else listOfNotNull(audio.getOrNull(position))
    return (!hasVideo || video.any { it.isPlaying }) && (!hasAudio || expectedAudio.any { it.isPlaying })
}

/** The indices of the audio [tracks] that AVPlayer would mix with the chosen one. */
internal fun PlaybackSource.findExtraAudio(tracks: List<PlayerTrack>): List<Int> {
    if (method != PlaybackMethod.DIRECT || audioTrack == null) return emptyList()
    val audio = tracks.indices.filter { tracks[it].mediaType == AVMediaTypeAudio }
    return audio.filterIndexed { position, index -> position != audioTrack && tracks[index].isPlaying }
}

/** The position of the subtitle [id] among those of [PlaybackSource.masterUrl], null when it isn't one of them. */
internal fun PlaybackSource.streamedSubtitleIndex(id: String?): Int? =
    subtitleTracks.filter { it.url != null }.indexOfFirst { it.id == id }.takeIf { masterUrl != null && it >= 0 }

/** Whether the format is the problem, and not the connection that may be behind it. */
internal fun NSError.isUnplayable(): Boolean {
    val errors = generateSequence(this) { it.userInfo[NSUnderlyingErrorKey] as? NSError }
    return errors.none { it.domain == NSURLErrorDomain } &&
        errors.any {
            (it.domain == AVFoundationErrorDomain && it.code in FORMAT_ERRORS) ||
                (it.domain == NSOSStatusErrorDomain && it.code in DECODER_ERRORS)
        }
}

/** Enough for every frame rate. */
private const val TIMESCALE = 600

internal fun Duration.toCMTime(): CValue<CMTime> = CMTimeMakeWithSeconds(toDouble(SECONDS), TIMESCALE)

private const val START_TOLERANCE_SECONDS = 0.5

/** Whether a player at [time] is at [position] already, or close enough to it. */
internal fun isNear(
    position: Duration,
    time: CValue<CMTime>,
): Boolean = abs(CMTimeGetSeconds(time) - position.toDouble(SECONDS)) <= START_TOLERANCE_SECONDS

/** Damaged sound is skipped without an error. The position is reported often enough to know it for all but very short files. */
internal fun hasEndedAtStart(
    position: Duration,
    duration: Duration,
): Boolean = position < 0.5.seconds && duration > 5.seconds

/** The position isn't enough to know the end, the player can be paused shortly before it, too. */
internal class EndDetector {
    /** Stays true until the position changes, also when the player is paused there. */
    var hasEnded = false
        private set
    private var endPosition: Duration? = null

    /** Has to be called when the player reports the end. */
    fun onEnd(isSeeking: Boolean) {
        // Otherwise it belongs to the old position.
        if (!isSeeking) hasEnded = true
    }

    /** Has to be called regularly, the buttons of the small window seek without telling. */
    fun onPosition(position: Duration) {
        if (!hasEnded) return
        val end = endPosition ?: position.also { endPosition = it }
        if (position < end - 1.seconds) reset()
    }

    fun staysAtEnd(
        position: Duration,
        duration: Duration,
    ): Boolean = hasEnded && duration > ZERO && position >= duration - 0.5.seconds

    fun reset() {
        hasEnded = false
        endPosition = null
    }
}

/** Finds out when the system paused the player, it only reports the state. */
internal class SystemPauseDetector {
    private var pausedTicks = 0

    /**
     * Has to be called regularly.
     *
     * @param shouldPlay false when there is another reason for [isPaused].
     * @return whether the system paused it. It can be paused for a moment before it starts.
     */
    fun update(
        isPaused: Boolean,
        shouldPlay: Boolean,
    ): Boolean {
        pausedTicks = if (isPaused && shouldPlay) pausedTicks + 1 else 0
        return pausedTicks >= 2
    }
}

/** Calls, alarms and other apps end playback for a while. */
internal class InterruptionHandler {
    private var isWaiting = false

    /** @return whether to play or pause, null to change nothing. */
    fun onInterruption(
        type: ULong,
        options: ULong,
        isPlaying: Boolean,
    ): Boolean? {
        if (type == AVAudioSessionInterruptionTypeBegan) {
            // Reported again when another interruption starts before the end of the first.
            isWaiting = isWaiting || isPlaying
            return false.takeIf { isPlaying }
        }
        val continues = isWaiting && !isPlaying && options and AVAudioSessionInterruptionOptionShouldResume != 0uL
        isWaiting = false
        return true.takeIf { continues }
    }

    /** It doesn't continue by itself anymore. */
    fun cancel() {
        isWaiting = false
    }
}
