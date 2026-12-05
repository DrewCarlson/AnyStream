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

import anystream.models.DynamicRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AvPlayerCapabilitiesTest {
    @Test
    fun reportsOnlyFormatsThatAreKnownToWork() {
        val (mp4, mov) = create().direct

        assertEquals(setOf("mp4"), mp4.containers)
        assertEquals(listOf("h264", "hevc", "hevc", "hevc", "av1"), mp4.video.map { it.codec })
        assertEquals(listOf("aac", "alac", "ac3", "eac3", "eac3_joc", "flac"), mp4.audio.map { it.codec })
        assertEquals(setOf("mov"), mov.containers)
        assertEquals(listOf("h264", "hevc", "hevc", "hevc"), mov.video.map { it.codec })
        assertEquals(listOf("aac", "alac", "ac3", "eac3", "eac3_joc", "mp3", "pcm"), mov.audio.map { it.codec })
        assertTrue(mp4.video.none { it.interlaced })
    }

    @Test
    fun removesFormatsWithoutHardwareDecoder() {
        val mp4 = create(hasAv1Decoder = false, hasDolbyVisionDecoder = false).direct.first()

        assertEquals(listOf("h264", "hevc", "hevc"), mp4.video.map { it.codec })
        assertTrue(mp4.video.none { DynamicRange.DOLBY_VISION in it.dynamicRanges })
    }

    @Test
    fun usesTheHighestLevelTheSystemAccepts() {
        val rejected = setOf("avc1.640034", "hvc1.2.4.L180.B0", "av01.0.16M.10")
        val video = create(isPlayable = { it !in rejected }).direct.first().video

        assertEquals(listOf<Int?>(51, 180, 156, 180, 13), video.map { it.maxLevel })
    }

    @Test
    fun reportsNoCodecTheSystemRejects() {
        val capabilities = create(isPlayable = { false })

        assertTrue((capabilities.direct + capabilities.hls).all { it.video.isEmpty() })
        assertEquals(
            listOf("aac"),
            capabilities.direct
                .first()
                .audio
                .map { it.codec },
        )
    }

    @Test
    fun hlsIgnoresTheCodecTagOfTheFile() {
        val capabilities = create()
        val (ts, fmp4) = capabilities.hls

        assertEquals(setOf("ts"), ts.containers)
        assertEquals(listOf("h264"), ts.video.map { it.codec })
        assertEquals(setOf("fmp4"), fmp4.containers)
        assertEquals(listOf("hevc", "hevc", "av1"), fmp4.video.map { it.codec })
        assertEquals(listOf<Set<String>?>(setOf("Main"), setOf("Main 10"), setOf("Main")), fmp4.video.map { it.profiles })
        assertTrue(capabilities.hls.flatMap { it.video }.all { it.codecTags == null })
        assertTrue(capabilities.hls.all { format -> format.audio.map { it.codec } == listOf("aac", "ac3", "eac3", "eac3_joc") })
        assertFalse(capabilities.selectsAudioTrack)
    }

    private fun create(
        isPlayable: (String) -> Boolean = { true },
        hasAv1Decoder: Boolean = true,
        hasDolbyVisionDecoder: Boolean = true,
    ) = createAvPlayerCapabilities(isPlayable, hasAv1Decoder, hasDolbyVisionDecoder)
}
