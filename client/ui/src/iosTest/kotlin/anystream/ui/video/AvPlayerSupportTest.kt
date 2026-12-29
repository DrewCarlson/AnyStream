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
import anystream.models.SubtitleTrack
import kotlinx.cinterop.readValue
import platform.AVFAudio.AVAudioSessionInterruptionOptionShouldResume
import platform.AVFAudio.AVAudioSessionInterruptionTypeBegan
import platform.AVFAudio.AVAudioSessionInterruptionTypeEnded
import platform.AVFoundation.AVErrorFileFailedToParse
import platform.AVFoundation.AVErrorUnknown
import platform.AVFoundation.AVFoundationErrorDomain
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.kCMTimeInvalid
import platform.Foundation.NSError
import platform.Foundation.NSOSStatusErrorDomain
import platform.Foundation.NSURLErrorDomain
import platform.Foundation.NSURLErrorNetworkConnectionLost
import platform.Foundation.NSUnderlyingErrorKey
import platform.VideoToolbox.kVTVideoDecoderBadDataErr
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class AvPlayerSupportTest {
    private val video = PlayerTrack(AVMediaTypeVideo, isPlaying = true)
    private val audio = PlayerTrack(AVMediaTypeAudio, isPlaying = true)
    private val file = PlaybackSource("/video.mp4", "video/mp4", PlaybackMethod.DIRECT, audioTrack = 0)

    @Test
    fun needsEveryTrackOfTheSource() {
        assertTrue(file.canPlay(listOf(video, audio)))
        assertFalse(file.canPlay(listOf(video)))
        assertFalse(file.canPlay(listOf(audio)))
        assertFalse(file.canPlay(listOf(video.copy(isPlaying = false), audio)))
        assertFalse(file.canPlay(listOf(video, audio.copy(isPlaying = false))))
        assertTrue(file.copy(hasAudio = false, audioTrack = null).canPlay(listOf(video)))
        assertTrue(file.copy(hasVideo = false).canPlay(listOf(audio)))
    }

    @Test
    fun needsTheChosenAudioTrackOnlyInOriginalFiles() {
        val otherTrackPlays = listOf(video, audio.copy(isPlaying = false), audio)

        assertFalse(file.canPlay(otherTrackPlays))
        assertTrue(file.copy(audioTrack = 1).canPlay(otherTrackPlays))
        assertTrue(file.copy(method = PlaybackMethod.HLS_COPY, audioTrack = 1).canPlay(listOf(video, audio)))
    }

    @Test
    fun findsSubtitlesOfTheStream() {
        val stream = PlaybackSource(
            url = "/playlist.m3u8",
            mimeType = "application/vnd.apple.mpegURL",
            masterUrl = "/master.m3u8",
            subtitleTracks = listOf(
                SubtitleTrack("a", "subrip", url = "/a"),
                SubtitleTrack("image", "hdmv_pgs_subtitle", isImage = true),
                SubtitleTrack("b", "ass", url = "/b"),
            ),
        )

        assertEquals(listOf(0, null, 1, null), listOf("a", "image", "b", null).map(stream::streamedSubtitleIndex))
        assertEquals(null, stream.copy(masterUrl = null).streamedSubtitleIndex("a"))
    }

    @Test
    fun findsAudioThatPlaysNextToTheChosenTrack() {
        val allPlay = listOf(audio, video, audio, audio.copy(isPlaying = false))

        assertEquals(listOf(2), file.findExtraAudio(allPlay))
        assertEquals(listOf(0), file.copy(audioTrack = 1).findExtraAudio(allPlay))
        assertEquals(emptyList(), file.findExtraAudio(listOf(video, audio)))
        assertEquals(emptyList(), file.copy(audioTrack = null).findExtraAudio(allPlay))
        assertEquals(emptyList(), file.copy(method = PlaybackMethod.HLS_COPY).findExtraAudio(allPlay))
    }

    @Test
    fun separatesFormatFromConnectionErrors() {
        val connectionLost = NSError(NSURLErrorDomain, NSURLErrorNetworkConnectionLost, null)
        val badData = NSError(NSOSStatusErrorDomain, kVTVideoDecoderBadDataErr.toLong(), null)

        assertTrue(playerError(AVErrorFileFailedToParse).isUnplayable())
        assertTrue(playerError(AVErrorUnknown, badData).isUnplayable())
        assertFalse(playerError(AVErrorUnknown).isUnplayable())
        assertFalse(playerError(AVErrorFileFailedToParse, connectionLost).isUnplayable())
        assertFalse(connectionLost.isUnplayable())
    }

    @Test
    fun knowsWhetherItIsAtTheStart() {
        assertTrue(isNear(10.seconds, 10.seconds.toCMTime()))
        assertTrue(isNear(10.seconds, 9_700.milliseconds.toCMTime()))
        assertFalse(isNear(10.seconds, 10_600.milliseconds.toCMTime()))
        assertFalse(isNear(10.seconds, ZERO.toCMTime()))
        // The player doesn't know its position yet.
        assertFalse(isNear(10.seconds, kCMTimeInvalid.readValue()))
    }

    @Test
    fun reportsAPauseOfTheSystem() {
        val pause = SystemPauseDetector()

        assertFalse(pause.update(isPaused = true, shouldPlay = true))
        assertTrue(pause.update(isPaused = true, shouldPlay = true))
        // Reported, so it isn't expected to play anymore.
        assertFalse(pause.update(isPaused = true, shouldPlay = false))
        assertFalse(pause.update(isPaused = true, shouldPlay = true))
    }

    @Test
    fun ignoresPausesWithAnotherReason() {
        val pause = SystemPauseDetector()

        // Starts to play after a moment
        assertFalse(pause.update(isPaused = true, shouldPlay = true))
        assertFalse(pause.update(isPaused = false, shouldPlay = true))
        assertFalse(pause.update(isPaused = true, shouldPlay = true))
        // Seeking, at the end or paused by the user
        repeat(3) { assertFalse(pause.update(isPaused = true, shouldPlay = false)) }
        assertFalse(pause.update(isPaused = true, shouldPlay = true))
    }

    @Test
    fun remembersTheEndUntilThePositionChanges() {
        val end = EndDetector()

        assertFalse(end.hasEnded)
        assertFalse(end.staysAtEnd(60.seconds, duration = 60.seconds))
        end.onEnd(isSeeking = false)
        assertTrue(end.hasEnded)
        assertTrue(end.staysAtEnd(61.seconds, duration = 60.seconds))
        assertFalse(end.staysAtEnd(50.seconds, duration = 60.seconds))
        end.reset()
        assertFalse(end.hasEnded)
        // The small window seeks without telling, the last position isn't always exactly the end
        end.onEnd(isSeeking = false)
        listOf(59.8, 60.0, 59.9).forEach { end.onPosition(it.seconds) }
        assertTrue(end.hasEnded)
        end.onPosition(45.seconds)
        assertFalse(end.hasEnded)
        // Reported late, while it already goes back
        end.onEnd(isSeeking = true)
        assertFalse(end.hasEnded)
    }

    @Test
    fun continuesAfterAnInterruption() {
        val handler = InterruptionHandler()

        assertEquals(false, handler.begin(isPlaying = true))
        assertEquals(null, handler.begin(isPlaying = false))
        assertEquals(true, handler.end())
        assertEquals(null, handler.end())
    }

    @Test
    fun staysPausedAfterAnInterruption() {
        val handler = InterruptionHandler()

        // Paused before
        assertEquals(null, handler.begin(isPlaying = false))
        assertEquals(null, handler.end())

        // The other app keeps the sound
        handler.begin(isPlaying = true)
        assertEquals(null, handler.end(options = 0uL))
        assertEquals(null, handler.end())

        // The user started it already
        handler.begin(isPlaying = true)
        assertEquals(null, handler.end(isPlaying = true))

        // The user left the app
        handler.begin(isPlaying = true)
        handler.cancel()
        assertEquals(null, handler.end())
    }

    @Test
    fun seeksToPartsOfASecond() {
        assertEquals(12.35, CMTimeGetSeconds(12_350.milliseconds.toCMTime()), absoluteTolerance = 0.001)
        assertEquals(0.0, CMTimeGetSeconds(ZERO.toCMTime()))
    }

    private fun InterruptionHandler.begin(isPlaying: Boolean) =
        onInterruption(AVAudioSessionInterruptionTypeBegan, options = 0uL, isPlaying)

    private fun InterruptionHandler.end(
        options: ULong = AVAudioSessionInterruptionOptionShouldResume,
        isPlaying: Boolean = false,
    ) = onInterruption(AVAudioSessionInterruptionTypeEnded, options, isPlaying)

    private fun playerError(
        code: Long,
        cause: NSError? = null,
    ) = NSError(AVFoundationErrorDomain, code, cause?.let { mapOf<Any?, Any?>(NSUnderlyingErrorKey to it) })

    @Test
    fun damagedSoundEndsAtItsStart() {
        assertTrue(hasEndedAtStart(ZERO, 60.seconds))
        assertFalse(hasEndedAtStart(59.seconds, 60.seconds))
        assertFalse(hasEndedAtStart(ZERO, 1.seconds))
        assertFalse(hasEndedAtStart(ZERO, ZERO))
    }
}
