/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import anystream.ui.util.isTelevision

@Composable
internal fun AppTheme(
    isTelevision: Boolean = isTelevision(),
    content: @Composable () -> Unit,
) {
    MaterialTheme(
        colorScheme = colors,
        content = content,
        shapes = shapes,
        typography = getTypography(isTelevision),
    )
}

/**
 * Surfaces get lighter the closer they are: [ColorScheme.background] of a screen, [ColorScheme.surfaceContainer] for sheets, menus and
 * groups of rows, [ColorScheme.surfaceContainerHigh] for dialogs and [ColorScheme.surfaceContainerHighest] for cards, buttons and
 * places of pictures. Only the main action, progress and the selected place are red.
 */
internal val colors: ColorScheme = darkColorScheme(
    primary = Color(0xFFE21221),
    onPrimary = Color.White,
    secondaryContainer = Color(0xFF2A2D34),
    onSecondaryContainer = Color.White,
    background = Color(0xFF0B0C0F),
    onBackground = Color(0xFFF4F4F6),
    surface = Color(0xFF0B0C0F),
    onSurface = Color(0xFFF4F4F6),
    onSurfaceVariant = Color(0xFFABADB5),
    outline = Color(0xFF5B5E68),
    outlineVariant = Color(0xFF2A2D34),
    error = Color(0xFFFF7A80),
    surfaceContainerLowest = Color(0xFF0B0C0F),
    surfaceContainerLow = Color(0xFF16181D),
    surfaceContainer = Color(0xFF16181D),
    surfaceContainerHigh = Color(0xFF1E2026),
    surfaceContainerHighest = Color(0xFF2A2D34),
)
