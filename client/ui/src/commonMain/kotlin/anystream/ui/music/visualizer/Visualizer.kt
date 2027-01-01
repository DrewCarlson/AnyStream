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

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import anystream.ui.music.MusicPlayer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlin.math.min
import kotlin.math.roundToInt

internal fun SceneFrame.draw(
    renderer: SceneRenderer,
    scope: DrawScope,
) {
    renderer.reduced = reduced
    renderer.draw(scope, scene, phase, palette, blend, ::sample)
}

internal fun renderSize(
    window: IntSize,
    limit: Int,
): IntSize {
    val short = min(window.width, window.height)
    if (short <= limit) return window
    val scale = limit.toFloat() / short
    return IntSize((window.width * scale).roundToInt(), (window.height * scale).roundToInt())
}

@Composable
internal fun Visualizer(
    player: MusicPlayer,
    playing: Boolean,
    modifier: Modifier = Modifier,
    fullScreen: Boolean = false,
    mobileCover: Boolean = false,
    controlsVisible: Boolean = false,
) {
    val options = player.visuals
    val scene = options.scene
    val palette = options.palette
    val mode = options.detail
    val timeline = remember(player) { Timeline() }
    val detail = remember(mode, fullScreen) { Detail(mode) }
    var reduced by remember(detail, scene) { mutableStateOf(detail.reduced(scene, 0f)) }
    val frames = remember(timeline) { MutableStateFlow(timeline.frame(scene, palette, reduced)) }
    val cost = remember(detail, scene) { MutableStateFlow(0f) }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsState()
    val active = playing && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    LaunchedEffect(scene, palette, mode, fullScreen) {
        if (palette != palettes.lastIndex) timeline.drift.reset(palette)
        frames.value = timeline.frame(scene, palette, reduced)
    }
    if (active) {
        val pacer = remember(scene, detail) { FramePacer() }
        // Keep the decoder attached when the surface, scene or color changes.
        val advance by rememberUpdatedState<(Long, Float) -> Unit> { now, dt ->
            val dancing = scene == DANCE_SCENE
            timeline.advance(min(dt, .08f), palette, dancing)
            if (pacer.ready(now, dt, timeline.sound, reduced, fullScreen && controlsVisible, continuousMotion = dancing)) {
                reduced = detail.reduced(scene, maxOf(dt, cost.value))
                frames.value = timeline.frame(scene, palette, reduced)
            }
        }
        LaunchedEffect(player) {
            var previous = withFrameNanos { it }
            var feed: AudioFeed? = null
            val emit = timeline::add
            try {
                while (isActive) {
                    val now = withFrameNanos { it }
                    val dt = (now - previous) / 1e9f
                    previous = now
                    val current = player.audioFeed
                    if (feed !== current) {
                        feed?.stop()
                        feed = current
                    }
                    current?.poll(emit)
                    advance(now, dt)
                }
            } finally {
                feed?.stop()
            }
        }
    }
    val bounds = modifier.fillMaxSize()
    val limit = when {
        reduced -> 540
        mode == Detail.Mode.Full -> 1080
        else -> 720
    }
    when {
        fullScreen -> TelevisionCanvas(frames, scene, limit, { cost.value = it }, bounds)

        mobileCover -> key(scene, frames) {
            // Keep the previous Canvas visible until the native renderer has submitted its first frame.
            var ready by remember { mutableStateOf(false) }
            var failed by remember { mutableStateOf(false) }
            Box(bounds) {
                if (!failed) {
                    MobileShader(
                        frames,
                        scene,
                        limit,
                        onRenderTime = { cost.value = it },
                        onReady = { ready = true },
                        onFailure = { failed = true },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (!ready || failed) SceneCanvas(frames, active, Modifier.fillMaxSize())
            }
        }

        else -> SceneCanvas(frames, active, bounds)
    }
}

@Composable
internal expect fun MobileShader(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    onReady: () -> Unit,
    onFailure: () -> Unit,
    modifier: Modifier = Modifier,
)

@Composable
internal fun SceneCanvas(
    frames: StateFlow<SceneFrame>,
    active: Boolean,
    modifier: Modifier = Modifier,
) {
    val renderer = remember { SceneRenderer() }
    val frame = frames.collectAsState()
    Canvas(
        modifier.graphicsLayer {
            clip = true
            compositingStrategy = if (active) CompositingStrategy.Auto else CompositingStrategy.Offscreen
        },
    ) {
        frame.value.draw(renderer, this)
    }
}

@Composable
internal expect fun TelevisionCanvas(
    frames: StateFlow<SceneFrame>,
    scene: Int,
    limit: Int,
    onRenderTime: (Float) -> Unit,
    modifier: Modifier = Modifier,
)
