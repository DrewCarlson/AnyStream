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
import android.graphics.SurfaceTexture
import android.opengl.EGLConfig
import android.util.Log
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.concurrent.Executors
import android.opengl.EGL14 as EGL

@Composable
internal actual fun MobileShader(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    onReady: () -> Unit,
    onFailure: () -> Unit,
    modifier: Modifier,
) {
    val scope = rememberCoroutineScope()
    AndroidView(
        factory = { CoverTexture(it, scope, frames, scene, onReady, onFailure) },
        modifier = modifier,
        update = { it.configure(limit, onRenderTime) },
    )
}

/** A TextureView participates in the sheet's clipping, transforms and compositing. */
private class CoverTexture(
    context: Context,
    private val scope: CoroutineScope,
    private val frames: StateFlow<SceneFrame>,
    private val scene: Int,
    private val ready: () -> Unit,
    private val failure: () -> Unit,
) : TextureView(context),
    TextureView.SurfaceTextureListener {
    private var limit = 720
    private val sizes = MutableStateFlow(IntSize.Zero)
    private var job: Job? = null
    private var waiting = true

    @Volatile private var timing: (Float) -> Unit = {}

    init {
        surfaceTextureListener = this
        isFocusable = false
    }

    fun configure(
        limit: Int,
        timing: (Float) -> Unit,
    ) {
        this.timing = timing
        if (this.limit == limit) return
        this.limit = limit
        if (isAvailable) surfaceTexture?.let { resize(it, width, height) }
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        // A retained surface can resume without a size callback.
        if (isVisible && isAvailable) surfaceTexture?.let { resize(it, width, height) }
    }

    private fun resize(
        surface: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        if (width <= 0 || height <= 0) return
        val size = renderSize(IntSize(width, height), limit)
        // TextureView restores its full buffer size on visibility changes.
        // Reapply the cap even when the logical render size has not changed.
        surface.setDefaultBufferSize(size.width, size.height)
        sizes.value = size
    }

    override fun onSurfaceTextureAvailable(
        surface: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        val shader = shaderScene(scene) ?: return failure()
        resize(surface, width, height)
        // EGL contexts must stay on the same OS thread even across suspensions.
        val thread = Executors.newSingleThreadExecutor { Thread(it, "Visualizer GL") }.asCoroutineDispatcher()
        job = scope
            .launch(thread) {
                val egl = CoverEgl()
                try {
                    egl.open(surface)
                    val renderer = SceneGlRenderer(scene, shader) { post { failure() } }
                    renderer.onRenderTime = { timing(it) }
                    renderer.create()
                    var previous = IntSize.Zero
                    sizes.combine(frames) { size, frame -> size to frame }.collect { (size, frame) ->
                        if (frame.scene != scene || size.width <= 0 || size.height <= 0) return@collect
                        if (size != previous) {
                            renderer.resize(size.width, size.height)
                            previous = size
                        }
                        renderer.latest = frame
                        renderer.draw()
                        egl.present()
                    }
                } catch (error: IllegalStateException) {
                    Log.w("CoverTexture", "Cannot render cover", error)
                    post { failure() }
                } finally {
                    egl.close()
                }
            }.also { it.invokeOnCompletion { thread.close() } }
    }

    override fun onSurfaceTextureSizeChanged(
        surface: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        resize(surface, width, height)
    }

    override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {
        if (waiting) {
            waiting = false
            ready()
        }
    }

    override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
        val drawing = job ?: return true
        job = null
        drawing.cancel()
        drawing.invokeOnCompletion { surface.release() }
        return false
    }
}

private class CoverEgl {
    private val display = EGL.eglGetDisplay(EGL.EGL_DEFAULT_DISPLAY)
    private var context = EGL.EGL_NO_CONTEXT
    private var window = EGL.EGL_NO_SURFACE

    fun open(surface: SurfaceTexture) {
        check(EGL.eglInitialize(display, null, 0, null, 0))
        val attributes = intArrayOf(
            EGL.EGL_SURFACE_TYPE,
            EGL.EGL_WINDOW_BIT,
            EGL.EGL_RENDERABLE_TYPE,
            EGL.EGL_OPENGL_ES2_BIT,
            EGL.EGL_RED_SIZE,
            8,
            EGL.EGL_GREEN_SIZE,
            8,
            EGL.EGL_BLUE_SIZE,
            8,
            EGL.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        check(EGL.eglChooseConfig(display, attributes, 0, configs, 0, 1, IntArray(1), 0))
        val config = checkNotNull(configs[0])
        context = EGL.eglCreateContext(display, config, EGL.EGL_NO_CONTEXT, intArrayOf(EGL.EGL_CONTEXT_CLIENT_VERSION, 2, EGL.EGL_NONE), 0)
        check(context != EGL.EGL_NO_CONTEXT)
        window = EGL.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL.EGL_NONE), 0)
        check(window != EGL.EGL_NO_SURFACE)
        check(EGL.eglMakeCurrent(display, window, window, context))
    }

    fun present() = check(EGL.eglSwapBuffers(display, window))

    fun close() {
        EGL.eglMakeCurrent(display, EGL.EGL_NO_SURFACE, EGL.EGL_NO_SURFACE, EGL.EGL_NO_CONTEXT)
        if (window != EGL.EGL_NO_SURFACE) EGL.eglDestroySurface(display, window)
        if (context != EGL.EGL_NO_CONTEXT) EGL.eglDestroyContext(display, context)
        EGL.eglReleaseThread()
        EGL.eglTerminate(display)
    }
}
