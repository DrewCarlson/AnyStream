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
import android.os.Build
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import anystream.ui.util.prefersReducedMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

@Composable
internal actual fun TelevisionCanvas(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    modifier: Modifier,
) {
    val shader = shaderScene(scene)
    var failed by remember(scene) { mutableStateOf(false) }
    if (shader != null && !failed) {
        key(scene, frames) {
            val context = LocalContext.current
            var ready by remember(context) { mutableStateOf(false) }
            val surface = remember(context) {
                ShaderSurface(context, scene, shader, onReady = { ready = true }, onFailure = { failed = true })
            }
            val fade = if (prefersReducedMotion()) 0 else 120
            Box(modifier) {
                AndroidView(
                    factory = { surface },
                    modifier = Modifier.fillMaxSize(),
                    update = { it.configure(limit, onRenderTime) },
                )
                // Cover the empty surface through EGL creation, shader compilation
                // and the first buffer swap. Both layers use the same timeline.
                AnimatedVisibility(visible = !ready, exit = fadeOut(tween(fade))) {
                    SceneCanvas(frames, active = true, modifier = Modifier.fillMaxSize())
                }
            }
            LaunchedEffect(surface, frames) { frames.collect(surface::submit) }
        }
        return
    }
    val scope = rememberCoroutineScope()
    AndroidView(
        factory = { SceneSurface(it, scope, frames) },
        modifier = modifier,
        update = { it.configure(limit, onRenderTime) },
    )
}

/** A separate, opaque buffer lets the compositor keep displaying the last frame while controls animate. */
private class SceneSurface(
    context: Context,
    private val scope: CoroutineScope,
    private val frames: StateFlow<SceneFrame>,
) : SurfaceView(context),
    SurfaceHolder.Callback {
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var job: Job? = null
    private var limit = 720

    @Volatile private var onRenderTime: (Float) -> Unit = {}

    init {
        holder.addCallback(this)
        isFocusable = false
    }

    fun configure(
        limit: Int,
        onRenderTime: (Float) -> Unit,
    ) {
        this.onRenderTime = onRenderTime
        this.limit = limit
        resize()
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

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(
        holder: SurfaceHolder,
        format: Int,
        width: Int,
        height: Int,
    ) {
        job?.cancel()
        job = scope.launch(worker) {
            val renderer = SceneRenderer()
            val draw = CanvasDrawScope()
            val density = Density(1f)
            // StateFlow conflates late frames. A paused scene gets one draw on creation or resize.
            frames.collect { frame ->
                val start = System.nanoTime()
                val canvas = if (Build.VERSION.SDK_INT >= 26) holder.lockHardwareCanvas() else holder.lockCanvas()
                if (canvas == null) return@collect
                try {
                    val size = Size(canvas.width.toFloat(), canvas.height.toFloat())
                    draw.draw(density, LayoutDirection.Ltr, Canvas(canvas), size) {
                        frame.draw(renderer, this)
                    }
                } finally {
                    holder.unlockCanvasAndPost(canvas)
                }
                onRenderTime((System.nanoTime() - start) / 1e9f)
            }
        }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        job?.cancel()
        job = null
    }
}
