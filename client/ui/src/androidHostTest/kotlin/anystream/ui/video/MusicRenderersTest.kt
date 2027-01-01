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

import androidx.media3.common.C
import anystream.ui.music.visualizer.Analyzer
import anystream.ui.music.visualizer.Sound
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class MusicRenderersTest {
    @Test
    fun `reads stereo PCM across buffer boundaries without changing playback buffers`() {
        for (encoding in listOf(C.ENCODING_PCM_16BIT, C.ENCODING_PCM_FLOAT)) {
            val analyzer = Analyzer(48000)
            val bands = mutableListOf<Sound>()
            repeat(16) { block ->
                val data = ByteBuffer.allocateDirect(4 + 8 * 700).order(ByteOrder.LITTLE_ENDIAN)
                data.putInt(0)
                repeat(700) { i ->
                    val sample = .5f * sin(2 * PI * (block * 700 + i) * 750 / analyzer.rate).toFloat()
                    if (encoding == C.ENCODING_PCM_FLOAT) {
                        data.putFloat(sample).putFloat(0f)
                    } else {
                        data.putShort((sample * 32767).toInt().toShort()).putShort(0)
                    }
                }
                data.flip()
                data.position(4)
                val readOnly = data.asReadOnlyBuffer().order(data.order())
                analyzer.readPcm(readOnly, encoding, channels = 2) { _, sound -> bands.add(sound) }
                assertEquals(4, readOnly.position())
                assertEquals(data.limit(), readOnly.limit())
            }
            assertEquals(14, bands.size)
            assertTrue(bands.last().mid > .4f)
            assertTrue(bands.last().low < .1f && bands.last().high < .1f)
        }
    }
}
