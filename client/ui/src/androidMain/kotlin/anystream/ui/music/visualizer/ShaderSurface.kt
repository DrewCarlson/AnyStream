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

import android.content.Context
import android.opengl.GLSurfaceView
import android.util.Log
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import android.opengl.GLES20 as GL

/** GLSurfaceView owns the EGL context and render thread. A paused frame needs no swaps. */
internal class ShaderSurface(
    context: Context,
    scene: Int,
    shader: ShaderScene,
    onReady: () -> Unit,
    onFailure: () -> Unit,
) : GLSurfaceView(context) {
    private val renderer = SceneGlRenderer(scene, shader) { post { onFailure() } }
    private var limit = 1080

    init {
        setEGLContextClientVersion(2)
        setRenderer(object : Renderer {
            override fun onSurfaceCreated(
                gl: GL10,
                config: EGLConfig,
            ) = renderer.create()

            override fun onSurfaceChanged(
                gl: GL10,
                width: Int,
                height: Int,
            ) = renderer.resize(width, height)

            private var waitingForFrame = true

            override fun onDrawFrame(gl: GL10) {
                if (renderer.draw() && waitingForFrame) {
                    waitingForFrame = false
                    // GLSurfaceView swaps buffers after onDrawFrame returns. The next
                    // queued event runs after that swap, even if playback is paused.
                    queueEvent { postOnAnimation { onReady() } }
                }
            }
        })
        renderMode = RENDERMODE_WHEN_DIRTY
        isFocusable = false
    }

    fun configure(
        limit: Int,
        onRenderTime: (Float) -> Unit,
    ) {
        renderer.onRenderTime = onRenderTime
        if (this.limit != limit) {
            this.limit = limit
            resize()
        }
    }

    fun submit(frame: SceneFrame) {
        renderer.latest = frame
        requestRender()
    }

    override fun onSizeChanged(
        w: Int,
        h: Int,
        oldw: Int,
        oldh: Int,
    ) {
        super.onSizeChanged(w, h, oldw, oldh)
        resize()
    }

    private fun resize() {
        if (width <= 0 || height <= 0) return
        val size = renderSize(IntSize(width, height), limit)
        holder.setFixedSize(size.width, size.height)
    }
}

internal class SceneGlRenderer(
    private val scene: Int,
    private val shader: ShaderScene,
    private val fallback: () -> Unit,
) {
    @Volatile var latest: SceneFrame? = null

    @Volatile var onRenderTime: (Float) -> Unit = {}
    private val inputs = ShaderInputs(shader.swatches)
    private val buffers = IntArray(1)
    private var vertexCount = 0
    private var light = false
    private var time = 0
    private var bands = 0
    private var palette = 0
    private var program = 0
    private var size = Size.Zero
    private var failed = false

    private fun uploadMesh(reduced: Boolean) {
        val batch = shader.mesh(size, reduced)
        val bytes = batch.used * 4
        val buffer = ByteBuffer.allocateDirect(bytes).order(ByteOrder.nativeOrder()).asFloatBuffer()
        buffer.put(batch.data, 0, batch.used)
        buffer.rewind()
        GL.glBindBuffer(GL.GL_ARRAY_BUFFER, buffers[0])
        GL.glBufferData(GL.GL_ARRAY_BUFFER, bytes, buffer, GL.GL_STATIC_DRAW)
        val stride = SceneMesh.STRIDE * 4
        GL.glVertexAttribPointer(0, 4, GL.GL_FLOAT, false, stride, 0)
        GL.glVertexAttribPointer(1, 4, GL.GL_FLOAT, false, stride, 16)
        GL.glUniform1f(GL.glGetUniformLocation(program, "extent"), batch.extent)
        vertexCount = batch.used / SceneMesh.STRIDE
        light = reduced
    }

    fun create() {
        try {
            program = GL.glCreateProgram()
            attach(GL.GL_VERTEX_SHADER, shader.code.vertex)
            attach(GL.GL_FRAGMENT_SHADER, shader.code.fragment)
            GL.glBindAttribLocation(program, 0, "item")
            GL.glBindAttribLocation(program, 1, "seed")
            GL.glLinkProgram(program)
            val status = IntArray(1)
            GL.glGetProgramiv(program, GL.GL_LINK_STATUS, status, 0)
            check(status[0] != 0) { GL.glGetProgramInfoLog(program) }
            GL.glUseProgram(program)
            GL.glGenBuffers(1, buffers, 0)
            vertexCount = 0
            time = GL.glGetUniformLocation(program, "time")
            bands = GL.glGetUniformLocation(program, "bands[0]")
            palette = GL.glGetUniformLocation(program, "palette[0]")
            for (i in 0..1) GL.glEnableVertexAttribArray(i)
            if (shader.opaque) GL.glDisable(GL.GL_BLEND) else GL.glEnable(GL.GL_BLEND)
            GL.glBlendFunc(GL.GL_SRC_ALPHA, GL.GL_ONE_MINUS_SRC_ALPHA)
        } catch (error: IllegalStateException) {
            fail(error.message)
        }
    }

    private fun fail(reason: String?) {
        failed = true
        Log.w("ShaderSurface", "Falling back to Canvas: $reason")
        fallback()
    }

    private fun attach(
        type: Int,
        source: String,
    ) {
        val shader = GL.glCreateShader(type)
        try {
            GL.glShaderSource(shader, source)
            GL.glCompileShader(shader)
            val status = IntArray(1)
            GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, status, 0)
            check(status[0] != 0) { GL.glGetShaderInfoLog(shader) }
            GL.glAttachShader(program, shader)
        } finally {
            GL.glDeleteShader(shader)
        }
    }

    fun resize(
        width: Int,
        height: Int,
    ) {
        if (failed || width <= 0 || height <= 0) return
        GL.glViewport(0, 0, width, height)
        val next = Size(width.toFloat(), height.toFloat())
        if (size != next) vertexCount = 0
        size = next
        val scale = size.minDimension / 600f
        GL.glUniform2f(GL.glGetUniformLocation(program, "projection"), scale * 2 / width, -scale * 2 / height)
        GL.glUniform1f(GL.glGetUniformLocation(program, "pixels"), scale)
        Log.d("ShaderSurface", "GPU geometry ${titles[scene]} ${width}x$height")
    }

    fun draw(): Boolean {
        val frame = latest ?: return false
        if (failed || size == Size.Zero || frame.scene != scene) return false
        val start = System.nanoTime()
        if (vertexCount == 0 || frame.reduced != light) uploadMesh(frame.reduced)
        inputs.update(frame)
        val color = inputs.clear
        GL.glClearColor(color.red, color.green, color.blue, 1f)
        GL.glClear(GL.GL_COLOR_BUFFER_BIT)
        GL.glUniform1f(time, frame.phase)
        GL.glUniform3fv(bands, inputs.audio.size / 3, inputs.audio, 0)
        GL.glUniform3fv(palette, inputs.inks.size / 3, inputs.inks, 0)
        GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, vertexCount)
        val error = GL.glGetError()
        if (error != GL.GL_NO_ERROR) fail("GL error $error")
        onRenderTime((System.nanoTime() - start) / 1e9f)
        return !failed
    }
}
