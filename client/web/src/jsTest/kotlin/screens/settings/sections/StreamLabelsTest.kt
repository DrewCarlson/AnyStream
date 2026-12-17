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
package anystream.screens.settings.sections

import anystream.models.HardwareStep
import anystream.models.MediaLinkId
import anystream.models.PlaybackReason
import anystream.models.PlaybackSessionId
import anystream.models.TranscodeDecision
import anystream.models.TranscodeSession
import kotlin.test.Test
import kotlin.test.assertEquals

class StreamLabelsTest {
    private fun label(
        encoder: String?,
        isHardware: Boolean = true,
    ) = encoderLabel(
        TranscodeSession(
            sessionId = PlaybackSessionId("session"),
            mediaLinkId = MediaLinkId("link"),
            mediaPath = "",
            outputPath = "",
            ffmpegCommand = "",
            runtime = 0.0,
            segmentCount = 0,
            segmentLength = 0,
            startSegment = 0,
            endSegment = 0,
            startTime = 0.0,
            endTime = 0.0,
            lastTranscodedSegment = 0,
            state = TranscodeSession.State.RUNNING,
            transcodedSegments = emptyList(),
            transcodeDecision = TranscodeDecision.FULL,
            videoEncoder = encoder,
            isHardwareEncoded = isHardware,
        ),
    )

    @Test
    fun namesTheEncoder() {
        assertEquals("Hardware (NVENC)", label("h264_nvenc"))
        assertEquals("Hardware (Quick Sync)", label("h264_qsv"))
        assertEquals("Hardware (VideoToolbox)", label("h264_videotoolbox"))
        assertEquals("Hardware (VAAPI)", label("h264_vaapi"))
        assertEquals("Hardware (Rockchip)", label("h264_rkmpp"))
        assertEquals("Hardware (NVENC, HEVC)", label("hevc_nvenc"))
        assertEquals("Hardware (Quick Sync, AV1)", label("av1_qsv"))
        assertEquals("Software", label("libx264", isHardware = false))
        assertEquals(null, label(null, isHardware = false))
    }

    @Test
    fun namesWhatTheHardwareDoes() {
        assertEquals(null, hardwareStepsLabel(emptySet()))
        assertEquals("decoding, scaling, encoding", hardwareStepsLabel(setOf(HardwareStep.ENCODE, HardwareStep.DECODE, HardwareStep.SCALE)))
    }

    @Test
    fun namesWhatIsEncoded() {
        assertEquals("Converted", partialLabel(TranscodeDecision.FULL))
        assertEquals("Video converted", partialLabel(TranscodeDecision.VIDEO_ONLY))
        assertEquals("Audio converted", partialLabel(TranscodeDecision.AUDIO_ONLY))
    }

    @Test
    fun joinsReasons() {
        assertEquals("", reasonsLabel(emptySet()))
        assertEquals("Quality chosen by the user", reasonsLabel(setOf(PlaybackReason.QUALITY)))
        assertEquals("Bandwidth limit", reasonsLabel(setOf(PlaybackReason.BANDWIDTH_LIMIT)))
        assertEquals("Night mode", reasonsLabel(setOf(PlaybackReason.AUDIO_MODE)))
        assertEquals("Image subtitles", reasonsLabel(setOf(PlaybackReason.SUBTITLES)))
        assertEquals("Subtitles for another device", reasonsLabel(setOf(PlaybackReason.STREAMED_SUBTITLES)))
        assertEquals(
            "HDR, audio codec",
            reasonsLabel(setOf(PlaybackReason.VIDEO_DYNAMIC_RANGE, PlaybackReason.AUDIO_CODEC)),
        )
    }
}
