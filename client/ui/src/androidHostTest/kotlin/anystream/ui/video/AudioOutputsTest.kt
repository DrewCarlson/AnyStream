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

import android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
import android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
import android.media.AudioDeviceInfo.TYPE_HDMI
import android.media.AudioDeviceInfo.TYPE_HDMI_ARC
import android.media.AudioFormat.ENCODING_AC3
import android.media.AudioFormat.ENCODING_E_AC3_JOC
import android.media.AudioFormat.ENCODING_PCM_16BIT
import android.media.AudioFormat.ENCODING_PCM_FLOAT
import kotlin.test.Test
import kotlin.test.assertEquals

class AudioOutputsTest {
    private fun output(
        type: Int,
        vararg channels: Int,
    ) = AudioOutput(type, listOf(OutputFormat(ENCODING_PCM_16BIT, channels.toList())))

    @Test
    fun `only connected receivers play surround sound`() {
        val speaker = output(TYPE_BUILTIN_SPEAKER, 1, 2, 6)
        val receiver = output(TYPE_HDMI, 2, 6, 8)
        val cases = mapOf(
            emptyList<AudioOutput>() to null,
            listOf(speaker) to null,
            listOf(speaker, receiver) to 8,
            listOf(speaker, output(TYPE_HDMI_ARC, 2)) to 2,
            // It doesn't tell what it plays.
            listOf(output(TYPE_HDMI)) to null,
            listOf(speaker, receiver, output(TYPE_BLUETOOTH_A2DP, 2)) to null,
        )
        cases.forEach { (outputs, expected) -> assertEquals(expected, findOutputChannels(outputs)) }
    }

    @Test
    fun `surround sound that only the television decodes doesn't count`() {
        val formats = listOf(OutputFormat(ENCODING_PCM_16BIT, listOf(2)), OutputFormat(ENCODING_AC3, listOf(2, 6)))
        assertEquals(2, findOutputChannels(listOf(AudioOutput(TYPE_HDMI, formats))))
    }

    @Test
    fun `older devices count as stereo when the channels may belong to another format`() {
        fun findChannels(
            encodings: List<Int>,
            canPlaySurround: Boolean = false,
        ) = findOutputChannels(listOf(AudioOutput(TYPE_HDMI, findFormats(encodings, listOf(2, 6, 8), canPlaySurround))))

        assertEquals(8, findChannels(listOf(ENCODING_PCM_16BIT, ENCODING_PCM_FLOAT)))
        assertEquals(2, findChannels(listOf(ENCODING_PCM_16BIT, ENCODING_E_AC3_JOC)))
        assertEquals(6, findChannels(listOf(ENCODING_PCM_16BIT, ENCODING_E_AC3_JOC), canPlaySurround = true))
    }
}
