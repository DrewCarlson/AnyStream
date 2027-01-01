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
package anystream.ui.music.visualizer

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

internal class RecordBatch(
    size: MeshSize,
    reduced: Boolean,
) : SceneMesh(size, reduced) {
    private fun disk(layer: Int) {
        strip(1) { u, edge -> vertex(5, layer.toFloat(), 0f, edge, u * 2 - 1, edge) }
    }

    private fun ring(
        index: Int,
        arc: Int,
    ) {
        strip(if (arc < 0) 64 else 12) { u, edge ->
            val angle = u * (2 * PI).toFloat()
            vertex(8, index.toFloat(), arc.toFloat(), edge, cos(angle), sin(angle), u)
        }
    }

    init {
        val samples = if (reduced) 68 else 100
        val lanes = ceil(extent / 58).toInt() + 1
        for (j in -lanes until lanes) {
            for (i in 0..(if (reduced) 3 else 5)) {
                val part = if (i <= 1) i else 1 + (i - 1) * (if (reduced) 2 else 1)
                strip(samples) { u, edge ->
                    val p = (u * 2 - 1) * extent
                    vertex(
                        0,
                        (j + .5f) * 58,
                        part.toFloat(),
                        edge,
                        p,
                        exp(-p * p / 51000),
                        exp(-p * p / 146000),
                        j.mod(2).toFloat(),
                    )
                }
            }
            repeat(6) { i ->
                strip(1) { u, edge ->
                    vertex(1, (j + .5f) * 58, u, edge, noise(j * 43 + i), noise(j), noise(i + 37 * j))
                }
            }
        }

        val strands = if (reduced) 7 else 12
        repeat(2) { side ->
            repeat(strands) { i ->
                val v = i.toFloat() / (strands - 1)
                strip(58) { u, edge -> vertex(2, side.toFloat(), v, edge, u, 0f) }
                for (layer in 0..(if (i % 3 == 0) 2 else 1)) {
                    strip(1) { u, edge ->
                        vertex(
                            3,
                            side + noise(i + 21) * .5f,
                            v,
                            layer.toFloat(),
                            u * 2 - 1,
                            edge,
                            i.toFloat(),
                            noise(i),
                        )
                    }
                }
            }
        }

        // Even at maximum displacement a scallop cannot reach beyond this margin.
        val length = kotlin.math.hypot(size.width, size.height) / (2 * scale)
        for (side in -1..1 step 2) {
            for (row in 0..2) {
                val offset = 2 * x * y / length * (.91f + row * .19f)
                for (i in -7..7) {
                    val along = i * 111f + row * 51
                    val px = (along * x - offset * y) / length
                    val py = (along * y + offset * x) / length
                    if (abs(px) > x + 190 || abs(py) > y + 190) continue
                    strip(1) { u, edge ->
                        vertex(
                            4,
                            i.toFloat(),
                            row.toFloat(),
                            side.toFloat(),
                            u * 2 - 1,
                            edge,
                            offset,
                            noise(i + row * 35),
                        )
                    }
                }
            }
        }

        disk(0)
        ring(-1, -1)
        repeat(120) { i ->
            val angle = i * (2 * PI / 120).toFloat()
            strip(1) { u, edge -> vertex(6, i.toFloat(), u, edge, cos(angle), sin(angle), noise(i)) }
            if (i % 5 == 0) {
                strip(1) { u, edge -> vertex(7, i.toFloat(), u * 2 - 1, edge, cos(angle), sin(angle), noise(i)) }
            }
        }
        disk(1)
        repeat(9) { i -> for (arc in -1..1) ring(i, arc) }
        disk(2)
        disk(3)
    }
}

internal val recordShader = ShaderScene(
    intArrayOf(0x15151e, 0xfff4dc, 0xff081c, 0xc7081c, 0xff9273, 0x090912, 0xffe6ce),
    ShaderPrograms.record,
    ::RecordBatch,
)
