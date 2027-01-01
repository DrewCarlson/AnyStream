/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import anystream.ui.music.visualizer.*
import kotlinx.browser.window
import org.w3c.dom.HTMLCanvasElement
import org.w3c.dom.events.Event
import kotlin.math.roundToInt

/** The shared shader sources target GLSL ES 1.00, including on WebGL 1. */
internal class WebScene(
    private val gl: dynamic,
    private val scene: ShaderScene,
) {
    private val inputs = ShaderInputs(scene.swatches)
    private val program = gl.createProgram()
    private val buffer = gl.createBuffer()
    private var vertices = 0

    private fun attach(
        type: Int,
        source: String,
    ) {
        val shader = gl.createShader(type)
        try {
            gl.shaderSource(shader, source)
            gl.compileShader(shader)
            check(gl.getShaderParameter(shader, gl.COMPILE_STATUS) == true) {
                "${scene.code.name}: ${gl.getShaderInfoLog(shader)}"
            }
            gl.attachShader(program, shader)
        } finally {
            gl.deleteShader(shader)
        }
    }

    init {
        try {
            attach(gl.VERTEX_SHADER, scene.code.vertex)
            attach(gl.FRAGMENT_SHADER, scene.code.fragment)
            gl.bindAttribLocation(program, 0, "item")
            gl.bindAttribLocation(program, 1, "seed")
            gl.linkProgram(program)
            check(gl.getProgramParameter(program, gl.LINK_STATUS) == true) { "${scene.code.name}: ${gl.getProgramInfoLog(program)}" }
            gl.useProgram(program)
            gl.bindBuffer(gl.ARRAY_BUFFER, buffer)
            for (i in 0..1) {
                gl.enableVertexAttribArray(i)
                gl.vertexAttribPointer(i, 4, gl.FLOAT, false, SceneMesh.STRIDE * 4, i * 16)
            }
            if (scene.opaque) gl.disable(gl.BLEND) else gl.enable(gl.BLEND)
            gl.blendFunc(gl.SRC_ALPHA, gl.ONE_MINUS_SRC_ALPHA)
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    private val time = gl.getUniformLocation(program, "time")
    private val bands = gl.getUniformLocation(program, "bands[0]")
    private val palette = gl.getUniformLocation(program, "palette[0]")

    fun resize(
        width: Int,
        height: Int,
        reduced: Boolean,
    ) {
        val size = MeshSize(width.toFloat(), height.toFloat())
        val scale = size.minDimension / 600f
        val mesh = scene.mesh(size, reduced)
        gl.viewport(0, 0, width, height)
        gl.bufferData(gl.ARRAY_BUFFER, mesh.data.asDynamic().subarray(0, mesh.used), gl.STATIC_DRAW)
        vertices = mesh.used / SceneMesh.STRIDE
        gl.uniform2f(gl.getUniformLocation(program, "projection"), 2 * scale / width, -2 * scale / height)
        gl.uniform1f(gl.getUniformLocation(program, "pixels"), scale)
        gl.uniform1f(gl.getUniformLocation(program, "extent"), mesh.extent)
    }

    fun draw(frame: SceneFrame) {
        inputs.update(frame)
        gl.clearColor(inputs.clear.red, inputs.clear.green, inputs.clear.blue, 1)
        gl.clear(gl.COLOR_BUFFER_BIT)
        gl.uniform1f(time, frame.phase)
        gl.uniform3fv(bands, inputs.audio)
        gl.uniform3fv(palette, inputs.inks)
        gl.drawArrays(gl.TRIANGLE_STRIP, 0, vertices)
    }

    fun close() {
        gl.useProgram(null)
        gl.deleteProgram(program)
        gl.deleteBuffer(buffer)
    }
}

internal class WebVisualizer(
    private val canvas: HTMLCanvasElement,
    private val player: MusicPlayer,
    private val settings: VisualSettings,
    private val failed: () -> Unit,
) {
    private val gl = canvas.asDynamic().getContext("webgl", js("({alpha:false, depth:false, antialias:false})"))
    private val timeline = Timeline()
    private val pacer = FramePacer()
    private var scene = -1
    private var palette = 0
    private var renderer: WebScene? = null
    private var reduced = false
    private var previous = 0.0
    private var resizeAt = 0.0
    private var width = 0
    private var height = 0
    private var request = 0
    private val lost: (Event) -> Unit = {
        it.preventDefault()
        window.cancelAnimationFrame(request)
        renderer = null
    }
    private val restored: (Event) -> Unit = { request = window.requestAnimationFrame(::tick) }

    init {
        canvas.addEventListener("webglcontextlost", lost)
        canvas.addEventListener("webglcontextrestored", restored)
        request = window.requestAnimationFrame(::tick)
    }

    private fun tick(now: Double) {
        try {
            check(gl != null) { "WebGL unavailable" }
            render(now)
            request = window.requestAnimationFrame(::tick)
        } catch (error: Throwable) {
            if (gl != null && gl.isContextLost() == true) return
            console.warn(error)
            failed()
        }
    }

    private fun render(now: Double) {
        val dt = ((now - previous) / 1000).coerceIn(0.0, .1).toFloat()
        previous = now
        val w = canvas.clientWidth
        val h = canvas.clientHeight
        if (w <= 0 || h <= 0) return
        if (w != width || h != height) {
            width = w
            height = h
            resizeAt = now + 90
        }
        val light = settings.detail.reduced(settings.scene, dt)
        val changed = scene != settings.scene || renderer == null
        val resize = changed || light != reduced || (resizeAt > 0 && now >= resizeAt)
        if (palette != settings.palette) {
            if (settings.palette == palettes.lastIndex) timeline.drift.reset(palette)
            palette = settings.palette
        }
        player.sample(timeline)
        val dancing = settings.scene == DANCE_SCENE && player.isPlaying && !player.isLoading
        timeline.advance(dt, palette, dancing)
        if (!resize && !pacer.ready((now * 1e6).toLong(), dt, timeline.sound, light, continuousMotion = dancing)) return
        if (changed) {
            renderer?.close()
            scene = settings.scene
            renderer = WebScene(gl, checkNotNull(shaderScene(scene)))
        }
        if (resize) {
            resizeAt = 0.0
            reduced = light
            val ratio = minOf(window.devicePixelRatio, (if (light) 960.0 else 1920.0) / maxOf(w, h))
            canvas.width = (w * ratio).roundToInt().coerceAtLeast(1)
            canvas.height = (h * ratio).roundToInt().coerceAtLeast(1)
            renderer!!.resize(canvas.width, canvas.height, light)
        }
        renderer!!.draw(timeline.frame(scene, palette, light))
    }

    fun close() {
        window.cancelAnimationFrame(request)
        canvas.removeEventListener("webglcontextlost", lost)
        canvas.removeEventListener("webglcontextrestored", restored)
        renderer?.close()
    }
}
