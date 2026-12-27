/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.rememberAppSettings
import kotlinx.coroutines.delay
import kotlin.math.min
import kotlin.time.Duration.Companion.milliseconds

private val VIEW_FINDER_MARGIN = Space.xxl
private val ZOOM_UPDATE_INTERVAL = 100.milliseconds
private const val ZOOM_TIME = 300

@Composable
internal expect fun isQrScannerSupported(): Boolean

/**
 * @param isEnabled false while something else covers it.
 * @param hint over the picture of the camera.
 */
@Composable
fun QrScanner(
    onScan: (String) -> Unit,
    modifier: Modifier = Modifier,
    isEnabled: Boolean = true,
    hint: @Composable BoxScope.() -> Unit = {},
) {
    var problem by remember { mutableStateOf<String?>(null) }
    var camera by remember { mutableStateOf<QrCamera?>(null) }
    val zoom = remember { QrScannerZoom() }
    val shownZoom = animateFloatAsState(zoom.ratio, if (zoom.isAnimated) tween(ZOOM_TIME) else snap())

    LaunchedEffect(camera) {
        val current = camera ?: return@LaunchedEffect
        snapshotFlow { shownZoom.value }.collect { current.setZoom(it) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(camera, isEnabled, lifecycle) {
        if (!isEnabled || camera == null) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(ZOOM_UPDATE_INTERVAL)
                zoom.update()
            }
        }
    }
    // Cameras lose their zoom in the background.
    LifecycleStartEffect(zoom) {
        onStopOrDispose { zoom.reset() }
    }

    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center,
    ) {
        QrScannerNative(
            onScan = { code ->
                zoom.onCodeRead()
                onScan(code)
            },
            onUnreadCode = zoom::onUnreadCode,
            onCameraStart = { started ->
                zoom.start(started.zoomRange)
                camera = started
            },
            onError = { problem = it },
        )
        val message = problem
        if (message == null) {
            QrCodeScannerOverlay()
            if (isEnabled) {
                QrScannerControls(zoom, onFocus = { camera?.focus(it) })
                hint()
            }
        } else {
            EmptyState(
                message = message,
                icon = Icons.Rounded.NoPhotography,
                modifier = Modifier.background(MaterialTheme.colorScheme.background),
                actionLabel = "Open system settings",
                onAction = rememberAppSettings().takeIf { message == CAMERA_DENIED },
            )
        }
    }
}

internal const val CAMERA_DENIED = "To pair a device, allow AnyStream to use the camera in your system settings."
internal const val CAMERA_UNAVAILABLE = "The camera isn't available right now."

/** What the scanner does with the camera of a device. */
internal interface QrCamera {
    val zoomRange: ClosedFloatingPointRange<Float>

    fun setZoom(ratio: Float)

    /** @param point where to focus in the preview, from 0 to 1. */
    fun focus(point: Offset)
}

/**
 * @param onUnreadCode gets the part of the image with a code that can't be read, from 0 to 1.
 * @param onError gets a message for the user when nothing can be scanned, and null once that is solved.
 */
@Composable
internal expect fun QrScannerNative(
    onScan: (String) -> Unit,
    onUnreadCode: (Rect) -> Unit,
    onCameraStart: (QrCamera) -> Unit,
    onError: (String?) -> Unit,
    modifier: Modifier = Modifier,
)

/** Two fingers zoom, a tap focuses. */
@Composable
internal fun QrScannerControls(
    zoom: QrScannerZoom,
    onFocus: (Offset) -> Unit,
    modifier: Modifier = Modifier,
) {
    val currentOnFocus by rememberUpdatedState(onFocus)
    Box(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(zoom) { detectPinch(zoom::pinch) }
            .pointerInput(Unit) {
                detectTapGestures { currentOnFocus(Offset(it.x / size.width, it.y / size.height)) }
            }.padding(VIEW_FINDER_MARGIN),
        contentAlignment = Alignment.Center,
    ) {
        // At the top of the view finder, in landscape there is text over its lower end.
        if (zoom.isSupported) {
            Box(Modifier.aspectRatio(1f), contentAlignment = Alignment.TopCenter) {
                ZoomButton(zoom, Modifier.padding(top = Space.xxs))
            }
        }
    }
}

@Composable
private fun ZoomButton(
    zoom: QrScannerZoom,
    modifier: Modifier = Modifier,
) {
    Text(
        text = zoom.label,
        style = MaterialTheme.typography.labelLarge,
        color = Color.White,
        textAlign = TextAlign.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clip(Corners.full)
            .background(Color.Black.copy(alpha = 0.6f))
            .clickable(
                onClickLabel = if (zoom.isZoomedIn) "Zoom out" else "Zoom in",
                role = Role.Button,
                onClick = zoom::toggle,
            ).semantics { contentDescription = "Zoom ${zoom.label}" }
            .widthIn(min = 48.dp)
            .padding(horizontal = Space.s, vertical = 6.dp),
    )
}

/** Leaves gestures with one finger to others. */
private suspend fun PointerInputScope.detectPinch(onPinch: (Float) -> Unit) =
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        do {
            val event = awaitPointerEvent()
            if (event.changes.count { it.pressed } > 1) {
                onPinch(event.calculateZoom())
                event.changes.forEach { it.consume() }
            }
        } while (event.changes.any { it.pressed })
    }

@Composable
private fun QrCodeScannerOverlay() {
    Canvas(modifier = Modifier.fillMaxSize()) {
        val margin = VIEW_FINDER_MARGIN.toPx()
        val radius = 40.dp.toPx()
        val viewFinderSize = min(size.width, size.height) - margin * 2
        val viewFinderLeft = (size.width - viewFinderSize) / 2
        val viewFinderTop = (size.height - viewFinderSize) / 2
        val viewFinderRect = Rect(
            offset = Offset(viewFinderLeft, viewFinderTop),
            size = Size(viewFinderSize, viewFinderSize),
        )

        val path = Path().apply {
            fillType = PathFillType.EvenOdd

            // Outer full-screen rectangle
            addRect(Rect(Offset.Zero, size))

            // Inner rounded rectangle
            addRoundRect(
                RoundRect(
                    rect = viewFinderRect,
                    cornerRadius = CornerRadius(radius, radius),
                ),
            )
        }

        drawPath(
            path = path,
            color = Color.Black.copy(alpha = 0.6f),
        )

        drawRoundRect(
            color = Color.White,
            topLeft = viewFinderRect.topLeft,
            size = viewFinderRect.size,
            cornerRadius = CornerRadius(radius, radius),
            style = Stroke(width = 3.dp.toPx()),
        )
    }
}
