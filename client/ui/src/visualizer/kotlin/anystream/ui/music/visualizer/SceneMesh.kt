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

/** Per-frame GPU data. The dancer packs affine transforms in place of raw bands. */
internal class ShaderInputs(
    private val swatches: IntArray,
) {
    private val colors = ColorCache()
    val inks = FloatArray(swatches.size * 3)
    val audio = FloatArray(64 * 3)
    var clear = meshRgb(0)
        private set

    fun update(frame: SceneFrame) {
        colors.begin(frame.palette, frame.blend)
        clear = colors.color(backgrounds[frame.scene])
        for (i in swatches.indices) {
            val color = colors.color(swatches[i])
            inks[3 * i] = color.red
            inks[3 * i + 1] = color.green
            inks[3 * i + 2] = color.blue
        }

        fun band(i: Int) = smoothSound(frame.sample(i), frame.sample(i + 1), frame.sample(i + 2), frame.sample(i + 3))
        if (frame.scene == DANCE_SCENE) {
            audio.dancePose(frame.phase, band(0), hipBounce(frame::sample), band(6))
            return
        }
        for (i in 0 until audio.size / 3) {
            val q = band(i)
            audio[3 * i] = q.low
            audio[3 * i + 1] = q.mid
            audio[3 * i + 2] = q.high
        }
    }
}

/**
 * Static triangle strips. The first attribute selects the shape and its indices.
 * The second carries immutable sample coordinates, directions and random seeds.
 * Positions and widths are evaluated in the vertex shader, never streamed per frame.
 */
internal open class SceneMesh(
    size: MeshSize,
    val reduced: Boolean,
) {
    var data = FloatArray(8192 * STRIDE)
        private set
    var used = 0
        private set
    private var separate = false
    protected val scale = size.minDimension / 600f
    val x = size.width / (2 * scale)
    val y = size.height / (2 * scale)
    val extent = (x + y) * .707107f

    fun vertex(
        kind: Int,
        index: Float,
        part: Float,
        edge: Float,
        a: Float,
        b: Float,
        c: Float = 0f,
        d: Float = 0f,
    ) {
        if (used + 3 * STRIDE > data.size) data = data.copyOf(data.size * 2)
        if (separate) {
            data.copyInto(data, used, used - STRIDE, used)
            used += 2 * STRIDE
        }
        data[used] = kind.toFloat()
        data[used + 1] = index
        data[used + 2] = part
        data[used + 3] = edge
        data[used + 4] = a
        data[used + 5] = b
        data[used + 6] = c
        data[used + 7] = d
        if (separate) data.copyInto(data, used - STRIDE, used, used + STRIDE)
        used += STRIDE
        separate = false
    }

    fun strip(
        steps: Int,
        point: (Float, Float) -> Unit,
    ) {
        separate = used != 0
        for (i in 0..steps) {
            val u = i.toFloat() / steps
            point(u, -1f)
            point(u, 1f)
        }
    }

    fun shape(
        kind: Int,
        index: Int = 0,
        part: Int = 0,
        layer: Int = 0,
        steps: Int = 1,
        a: Float = 0f,
        b: Float = 0f,
    ) {
        strip(steps) { u, edge ->
            vertex(kind, index.toFloat(), part.toFloat(), layer.toFloat(), u, edge, a, b)
        }
    }

    fun count(
        full: Int,
        light: Int,
    ) = if (reduced) light else full

    companion object {
        const val STRIDE = 8
    }
}

internal class ShaderCode(
    val name: String,
    val vertex: String,
    val fragment: String,
)

internal class ShaderScene(
    val swatches: IntArray,
    val code: ShaderCode,
    val mesh: (MeshSize, Boolean) -> SceneMesh,
    val opaque: Boolean = false,
)

internal fun shaderScene(scene: Int): ShaderScene? =
    when (scene) {
        0 -> jelliesShader
        1 -> tideShader
        2 -> cycloneShader
        3 -> koiShader
        4 -> slipstreamShader
        5 -> gardenShader
        6 -> flockShader
        7 -> ridgesShader
        8 -> trainShader
        9 -> loomShader
        10 -> reefShader
        11 -> pianoShader
        12 -> phaseShader
        13 -> echoShader
        14 -> horizonShader
        15 -> wingsShader
        DEFAULT_SCENE -> recordShader
        DANCE_SCENE -> danceShader
        else -> null
    }

/** std140 and Metal both align the vec3 arrays to 16 bytes. The first array
 * starts after projection, pixels, time and extent (rounded up to 32 bytes). */
internal class SceneUniforms(
    inputs: ShaderInputs,
) {
    private val palette = 8 + inputs.audio.size / 3 * 4
    val data = FloatArray(palette + inputs.inks.size / 3 * 4)

    fun update(
        inputs: ShaderInputs,
        size: MeshSize,
        extent: Float,
        time: Float,
    ) {
        val scale = size.minDimension / 600f
        data[0] = scale * 2 / size.width
        data[1] = -scale * 2 / size.height
        data[2] = scale
        data[3] = time
        data[4] = extent
        pack(inputs.audio, 8)
        pack(inputs.inks, palette)
    }

    private fun pack(
        source: FloatArray,
        start: Int,
    ) {
        var dst = start
        for (i in source.indices step 3) {
            data[dst] = source[i]
            data[dst + 1] = source[i + 1]
            data[dst + 2] = source[i + 2]
            dst += 4
        }
    }
}
