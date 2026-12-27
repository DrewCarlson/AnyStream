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
package anystream.ui.util

import android.content.Context
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display
import android.view.accessibility.CaptioningManager
import android.view.accessibility.CaptioningManager.CaptionStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.lifecycle.compose.LifecycleResumeEffect
import anystream.client.RefreshRateMode
import anystream.ui.video.SubtitleEdge
import anystream.ui.video.SubtitleLook

@Composable
internal actual fun systemSubtitleLook(): SubtitleLook? {
    val context = LocalContext.current
    val manager = remember(context) { context.getSystemService(CaptioningManager::class.java) } ?: return null
    var look by remember(manager) { mutableStateOf(manager.findLook()) }
    // The user can come back from the settings of the system.
    LifecycleResumeEffect(manager) {
        look = manager.findLook()
        onPauseOrDispose {}
    }
    return look
}

private fun CaptioningManager.findLook(): SubtitleLook {
    val style = userStyle
    return captionLook(
        fontScale = fontScale,
        color = style.foregroundColor.takeIf { style.hasForegroundColor() },
        background = style.backgroundColor.takeIf { style.hasBackgroundColor() },
        window = style.windowColor.takeIf { style.hasWindowColor() },
        edgeType = style.edgeType.takeIf { style.hasEdgeType() },
        edgeColor = style.edgeColor.takeIf { style.hasEdgeColor() },
        typeface = style.typeface,
    )
}

/** Null for everything that the user has left to the app. */
internal fun captionLook(
    fontScale: Float,
    color: Int?,
    background: Int?,
    window: Int?,
    edgeType: Int?,
    edgeColor: Int?,
    typeface: Typeface? = null,
): SubtitleLook {
    val default = SubtitleLook()
    val backgroundColor = background?.let { Color(it) } ?: default.background
    return SubtitleLook(
        scale = fontScale,
        color = color?.let { Color(it) } ?: default.color,
        edge = when (edgeType) {
            CaptionStyle.EDGE_TYPE_NONE -> SubtitleEdge.NONE

            CaptionStyle.EDGE_TYPE_OUTLINE -> SubtitleEdge.OUTLINE

            CaptionStyle.EDGE_TYPE_DROP_SHADOW, CaptionStyle.EDGE_TYPE_RAISED, CaptionStyle.EDGE_TYPE_DEPRESSED -> SubtitleEdge.SHADOW

            // Something has to keep the text readable.
            else -> if (backgroundColor.alpha > 0f) SubtitleEdge.NONE else default.edge
        },
        edgeColor = edgeColor?.let { Color(it) } ?: default.edgeColor,
        background = backgroundColor,
        window = window?.let { Color(it) } ?: default.window,
        fontFamily = typeface?.let { FontFamily(it) },
    )
}

@Composable
internal actual fun supportedRefreshRateModes(): List<RefreshRateMode> {
    val context = LocalContext.current
    return remember(context) { context.findSupportedRefreshRateModes() }
}

internal fun Context.findSupportedRefreshRateModes(): List<RefreshRateMode> {
    val modes = getSystemService(DisplayManager::class.java)
        .getDisplay(Display.DEFAULT_DISPLAY)
        ?.supportedModes
        .orEmpty()
    val rates = modes.map { it.refreshRate }.distinct()
    return if (rates.size > 1) findRefreshRateModes(Build.VERSION.SDK_INT) else emptyList()
}

/** Older versions can't tell whether a switch is seamless. */
internal fun findRefreshRateModes(version: Int): List<RefreshRateMode> =
    RefreshRateMode.entries.filter { it != RefreshRateMode.SEAMLESS || version >= Build.VERSION_CODES.R }
