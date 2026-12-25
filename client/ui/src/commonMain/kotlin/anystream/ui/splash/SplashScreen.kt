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
package anystream.ui.splash

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import anystream.ui.generated.resources.Res
import anystream.ui.generated.resources.as_logo
import anystream.ui.util.prefersReducedMotion
import org.jetbrains.compose.resources.vectorResource
import kotlin.time.Duration.Companion.milliseconds

/** The first frames of an app take long. The animation continues where it was instead of skipping a part. */
private val LONGEST_FRAME = 32.milliseconds

/**
 * Plays the logo over the [app], which already loads behind it. A tap or a key opens the app right away.
 *
 * @param isPlayed when it turns to false, the app opens
 * @param isStarted false as long as the launch screen of the system covers everything
 */
@Composable
fun SplashScreen(
    modifier: Modifier = Modifier,
    isPlayed: Boolean = true,
    isStarted: Boolean = true,
    app: @Composable () -> Unit,
) {
    val timeline = if (prefersReducedMotion()) StillTimeline else PlayTimeline
    var isShown by remember { mutableStateOf(isPlayed) }
    var nanos by remember { mutableLongStateOf(0L) }
    val skip = { nanos = maxOf(nanos, timeline.opensAt.inWholeNanoseconds) }
    if (isShown) {
        LaunchedEffect(isPlayed) { if (!isPlayed) skip() }
        LaunchedEffect(isStarted) {
            if (!isStarted) return@LaunchedEffect
            var last = withFrameNanos { it }
            while (nanos < timeline.end.inWholeNanoseconds) {
                val now = withFrameNanos { it }
                nanos += (now - last).coerceIn(0, LONGEST_FRAME.inWholeNanoseconds)
                last = now
            }
            isShown = false
        }
    }
    Box(
        modifier
            .fillMaxSize()
            // Nobody can see yet what a key would do in the app.
            .onPreviewKeyEvent { event ->
                if (isShown && event.type == KeyEventType.KeyDown) skip()
                isShown
            },
    ) {
        app()
        if (isShown) SplashAnimation(timeline, millis = { nanos / 1_000_000f }, onTap = skip)
    }
}

@Composable
private fun SplashAnimation(
    timeline: SplashTimeline,
    millis: () -> Float,
    onTap: () -> Unit,
) {
    val image = vectorResource(Res.drawable.as_logo)
    val logo = remember(image) { SplashLogo(image) }
    val currentOnTap by rememberUpdatedState(onTap)
    Canvas(
        Modifier
            .fillMaxSize()
            .graphicsLayer()
            .pointerInput(Unit) { detectTapGestures { currentOnTap() } },
    ) {
        with(timeline) { draw(logo, millis()) }
    }
}
