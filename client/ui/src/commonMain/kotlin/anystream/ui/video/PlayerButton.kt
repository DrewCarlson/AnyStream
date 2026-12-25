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
package anystream.ui.video

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Enough for a finger. */
internal val PLAYER_BUTTON_SIZE = 48.dp

internal val PLAYER_ICON_SIZE = 24.dp

/** Of what moves the position or plays another episode. */
internal val PLAYBACK_ICON_SIZE = 32.dp

/**
 * @param isEnabled the button stays focusable without it, a remote control would lose its place.
 * @param background for buttons that are directly on the picture.
 */
@Composable
internal fun PlayerButton(
    icon: ImageVector,
    name: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = PLAYER_BUTTON_SIZE,
    iconSize: Dp = PLAYER_ICON_SIZE,
    isEnabled: Boolean = true,
    background: Color = Color.Transparent,
) {
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .focusBorder(CircleShape)
            .clip(CircleShape)
            .background(background)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = name
                if (!isEnabled) disabled()
            },
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier.alpha(if (isEnabled) 1f else 0.4f).size(iconSize),
        )
    }
}

/** Shows which element has the focus, has to be in front of what makes it focusable. */
@Composable
internal fun Modifier.focusBorder(shape: Shape): Modifier {
    var isFocused by remember { mutableStateOf(false) }
    val border = if (isFocused) {
        Modifier.background(Color.White.copy(alpha = 0.2f), shape).border(2.dp, Color.White, shape)
    } else {
        Modifier
    }
    return onFocusChanged { isFocused = it.isFocused }.then(border)
}

/** Gives [requester] the focus while it [isWanted], unless something inside already has it. */
@Composable
internal fun Modifier.initialFocus(
    requester: FocusRequester,
    isWanted: Boolean,
): Modifier {
    var hasFocus by remember { mutableStateOf(false) }
    if (isWanted) LaunchedEffect(Unit) { if (!hasFocus) requester.requestFocus() }
    return onFocusChanged { hasFocus = it.hasFocus }
}
