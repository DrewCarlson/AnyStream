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

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Loader
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(UnstableApi::class)
class Media3PlaybackTest {
    private val direct = PlaybackSource("url", "video/x-matroska", PlaybackMethod.DIRECT, audioTrack = 1)
    private val hls = direct.copy(method = PlaybackMethod.HLS_COPY)

    private val video = group(MimeTypes.VIDEO_H265)
    private val audio = group(MimeTypes.AUDIO_AAC)
    private val otherAudio = group(MimeTypes.AUDIO_AC3, isSelected = false)

    @Test
    fun `finds the chosen audio track of original files`() {
        val tracks = tracks(otherAudio, video, audio)

        assertSame(audio, tracks.findChosenAudio(direct))
        assertNull(tracks.findChosenAudio(direct.copy(audioTrack = 2)))
        assertNull(tracks.findChosenAudio(direct.copy(audioTrack = null)))
        assertNull(tracks.findChosenAudio(hls))
    }

    @Test
    fun `needs the chosen audio track`() {
        assertTrue(tracks(video, otherAudio, audio).canPlay(direct))
        assertFalse(tracks(video, audio, otherAudio).canPlay(direct))
        assertFalse(tracks(video, audio).canPlay(direct))
        assertTrue(tracks(video, audio).canPlay(hls))
    }

    @Test
    fun `needs every track that the source has`() {
        assertFalse(tracks(video).canPlay(hls))
        assertFalse(tracks(audio).canPlay(hls))
        assertTrue(tracks(video).canPlay(hls.copy(hasAudio = false)))
        assertTrue(tracks(audio).canPlay(hls.copy(hasVideo = false)))
        assertFalse(tracks(group(MimeTypes.VIDEO_H265, C.FORMAT_UNSUPPORTED_SUBTYPE), audio).canPlay(hls))
    }

    @Test
    fun `needs a playable picture that isn't selected while only the sound plays`() {
        assertTrue(tracks(group(MimeTypes.VIDEO_H265, isSelected = false), audio).canPlay(hls))
        assertFalse(tracks(group(MimeTypes.VIDEO_H265, C.FORMAT_UNSUPPORTED_SUBTYPE, isSelected = false), audio).canPlay(hls))
        assertFalse(tracks(video, otherAudio).canPlay(hls))
    }

    @Test
    fun `needs only the existing tracks when an older server sent no method`() {
        val source = PlaybackSource("url", MimeTypes.APPLICATION_M3U8)

        assertTrue(tracks(video).canPlay(source))
        assertTrue(tracks(audio).canPlay(source))
        assertTrue(tracks(video, audio).canPlay(source))
        assertFalse(tracks(video, otherAudio).canPlay(source))
        assertFalse(tracks(group(MimeTypes.VIDEO_H264, C.FORMAT_UNSUPPORTED_SUBTYPE), audio).canPlay(source))
    }

    @Test
    fun `only Dolby Vision must not exceed what the decoder lists`() {
        val hdr = group(MimeTypes.VIDEO_H265, C.FORMAT_EXCEEDS_CAPABILITIES)
        val dolbyVision = group(MimeTypes.VIDEO_DOLBY_VISION, C.FORMAT_EXCEEDS_CAPABILITIES)

        assertTrue(tracks(hdr, audio).canPlay(hls))
        assertFalse(tracks(dolbyVision, audio).canPlay(hls))
        assertTrue(tracks(group(MimeTypes.VIDEO_DOLBY_VISION), audio).canPlay(hls))
    }

    @Test
    fun `separates format problems from network problems`() {
        val codes = listOf(
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
            PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
            PlaybackException.ERROR_CODE_DECODING_FAILED,
            PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_TIMEOUT,
        )

        assertEquals(codes.take(5), codes.filter { exception(it, IOException()).isUnplayable })
        val crash = Loader.UnexpectedLoaderException(IndexOutOfBoundsException())
        assertTrue(exception(PlaybackException.ERROR_CODE_IO_UNSPECIFIED, crash).isUnplayable)
    }

    @Test
    fun `only hanging output is a format problem, not hanging downloads`() {
        val types = listOf(
            StuckPlayerException.STUCK_PLAYING_NO_PROGRESS,
            StuckPlayerException.STUCK_BUFFERING_NOT_LOADING,
            StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS,
            StuckPlayerException.STUCK_SUPPRESSED,
        )

        val unplayable = types.filter {
            exception(PlaybackException.ERROR_CODE_TIMEOUT, StuckPlayerException(it, 10_000)).isUnplayable
        }
        assertEquals(types.take(1), unplayable)
    }

    private fun exception(
        code: Int,
        cause: Throwable,
    ) = PlaybackException(null, cause, code)

    private fun tracks(vararg groups: Tracks.Group) = Tracks(groups.toList())

    private fun group(
        mimeType: String,
        support: @C.FormatSupport Int = C.FORMAT_HANDLED,
        isSelected: Boolean = true,
    ): Tracks.Group {
        val format = Format.Builder().setSampleMimeType(mimeType).build()
        return Tracks.Group(TrackGroup(format), false, intArrayOf(support), booleanArrayOf(isSelected))
    }
}
