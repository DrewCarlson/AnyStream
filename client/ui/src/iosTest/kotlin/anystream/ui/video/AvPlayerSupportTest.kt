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
import platform.AVFoundation.AVErrorFileFailedToParse
import platform.AVFoundation.AVErrorUnknown
import platform.AVFoundation.AVFoundationErrorDomain
import platform.AVFoundation.AVMediaTypeAudio
import platform.AVFoundation.AVMediaTypeVideo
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

    private fun playerError(
        code: Long,
        cause: NSError? = null,
    ) = NSError(AVFoundationErrorDomain, code, cause?.let { mapOf<Any?, Any?>(NSUnderlyingErrorKey to it) })
}
