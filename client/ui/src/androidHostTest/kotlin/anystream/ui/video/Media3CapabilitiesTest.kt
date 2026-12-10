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
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.CodecSpecificDataUtil
import androidx.media3.common.util.UnstableApi
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val SDR_AND_HDR = setOf(DynamicRange.SDR, DynamicRange.HDR10, DynamicRange.HLG)

class Media3CapabilitiesTest {
    private val uhd60 = VideoLimit(3840, 2160, 60)
    private val fullHd60 = VideoLimit(1920, 1080, 60)

    @Test
    fun `asks for every codec with a valid codecs string`() {
        val queries = mutableListOf<VideoQuery>()
        detect { queries.add(it) }
        val codecs = queries.map { it.codecs }.toSet()

        assertTrue(codecs.containsAll(setOf("avc1.42000a", "avc1.640034", "hvc1.1.6.L186.B0", "hvc1.2.4.L30.B0")))
        assertTrue(codecs.containsAll(setOf("av01.0.00M.08", "av01.0.19M.10", "vp09.02.10.10", "dvhe.05.12")))
        val withoutCodecs = queries.filter { it.codecs == null }.map { it.mimeType }.toSet()
        assertEquals(setOf(MimeTypes.VIDEO_VP8, MimeTypes.VIDEO_MPEG2, MimeTypes.VIDEO_MP4V), withoutCodecs)
    }

    @Test
    @OptIn(UnstableApi::class)
    fun `media3 knows the profile and level of every codecs string`() {
        val queries = mutableListOf<VideoQuery>()
        // Every level is asked while only the lowest one is supported.
        val lowestLevel = "000a$|L30|00M".toRegex()
        detect { queries.add(it) && lowestLevel in it.codecs.orEmpty() }

        assertTrue(queries.map { it.codecs }.containsAll(listOf("avc1.64001f", "hvc1.2.4.L153.B0", "av01.0.13M.10")))
        queries.filter { it.codecs != null }.distinctBy { it.codecs }.forEach { query ->
            val format = Format
                .Builder()
                .setSampleMimeType(query.mimeType)
                .setCodecs(query.codecs)
                .build()
            assertNotNull(CodecSpecificDataUtil.getCodecProfileAndLevel(format), query.codecs)
        }
    }

    @Test
    fun `reports the highest level with the largest sizes`() {
        val video = detect { it.mimeType == MimeTypes.VIDEO_H264 && it.h264Level <= 51 && uhd60.covers(it.limit) }.video

        assertEquals(
            listOf(
                VideoFormat("h264", setOf("Constrained Baseline", "Baseline", "Main", "High"), 51, 8, listOf(uhd60)),
                VideoFormat("h264", setOf("High 10"), 51, 10, listOf(uhd60)),
            ),
            video,
        )
    }

    @Test
    fun `keeps the sizes of a decoder with a lower level`() {
        val limits = findLevelLimits(listOf(40, 51, 52)) { level, limit ->
            fullHd60.covers(limit) || (level <= 51 && uhd60.covers(limit))
        }

        assertEquals(listOf(52 to listOf(fullHd60), 51 to listOf(uhd60)), limits)
    }

    @Test
    fun `keeps smaller sizes with higher frame rates`() {
        val fullHd120 = VideoLimit(1920, 1080, 120)
        val limits = findLevelLimits(listOf(51)) { _, limit -> fullHd120.covers(limit) || uhd60.covers(limit) }

        assertEquals(listOf(51 to listOf(fullHd120, uhd60)), limits)
    }

    @Test
    fun `DASH streams can contain more codecs than those of HLS`() {
        val dash = detect { true }.dash.single()

        assertEquals(setOf("fmp4"), dash.containers)
        assertEquals(setOf("h264", "hevc", "av1", "vp9"), dash.video.map { it.codec }.toSet())
        assertEquals(setOf("aac", "ac3", "eac3", "eac3_joc", "opus"), dash.audio.map { it.codec }.toSet())
        assertTrue(dash.video.none { DynamicRange.DOLBY_VISION in it.dynamicRanges })
    }

    @Test
    fun `Main 10 includes HDR even if the decoder doesn't list it`() {
        val video = detect { it.codecs.orEmpty().startsWith("hvc1.2") && !it.isPq && uhd60.covers(it.limit) }.video

        assertEquals(listOf(VideoFormat("hevc", setOf("Main 10"), 186, 10, listOf(uhd60), SDR_AND_HDR)), video)
    }

    @Test
    fun `a decoder that only lists HDR10 is not used for other ranges`() {
        val video = detect { it.codecs.orEmpty().startsWith("hvc1.2") && it.isPq && uhd60.covers(it.limit) }.video

        assertEquals(setOf(DynamicRange.HDR10), video.single().dynamicRanges)
    }

    @Test
    fun `Dolby Vision is only played from the original file`() {
        val capabilities = detect { it.mimeType == MimeTypes.VIDEO_DOLBY_VISION && uhd60.covers(it.limit) }

        val format = capabilities.video.single()
        assertEquals("hevc", format.codec)
        assertEquals(setOf(DynamicRange.DOLBY_VISION), format.dynamicRanges)
        assertNull(format.maxLevel)
        assertTrue(capabilities.hls.all { it.video.isEmpty() })
    }

    @Test
    fun `HLS uses ts for h264 and fmp4 for hevc and av1`() {
        val hls = detect { true }.hls

        assertEquals(listOf(setOf("ts"), setOf("fmp4")), hls.map { it.containers })
        assertEquals(listOf(setOf("h264"), setOf("hevc", "av1")), hls.map { format -> format.video.map { it.codec }.toSet() })
        hls.forEach { format ->
            assertEquals(listOf("aac", "ac3", "eac3", "eac3_joc"), format.audio.map { it.codec })
        }
    }

    @Test
    fun `reports the most channels of every audio codec`() {
        val channels = mapOf(MimeTypes.AUDIO_AAC to 8, MimeTypes.AUDIO_E_AC3 to 6, MimeTypes.AUDIO_MPEG to 2)
        val audio = detect(channels) { true }.direct.single { "mkv" in it.containers }.audio

        assertEquals(
            listOf(AudioFormat("aac", 8), AudioFormat("mp3", 2), AudioFormat("eac3", 6), AudioFormat("pcm", 8)),
            audio,
        )
    }

    private val ClientCapabilities.video: List<VideoFormat>
        get() = direct.single { "mkv" in it.containers }.video

    private val VideoQuery.h264Level: Int
        get() = codecs!!.takeLast(2).toInt(16)

    private fun VideoLimit.covers(other: VideoLimit): Boolean =
        width >= other.width && height >= other.height && frameRate >= other.frameRate

    private fun detect(
        channels: Map<String, Int>? = null,
        isVideoSupported: (VideoQuery) -> Boolean,
    ) = createMedia3Capabilities(isVideoSupported) { mimeType, count ->
        channels == null || count <= (channels[mimeType] ?: 0)
    }
}
