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
package anystream.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipAnchorPosition
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import anystream.ui.theme.Corners
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusHighlight
import anystream.ui.util.focusShape

/**
 * A secondary action. Its [label] is a tooltip and what screen readers say.
 *
 * @param isFilled false next to a title, where only the icon is needed.
 * @param isEnabled the button stays focusable without it, a remote control would lose its place.
 * @param isFirst whether the focus starts here on its screen.
 * @param badge a short text at the corner, like the number of active filters. [state] has to tell it in words.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RoundIconButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFilled: Boolean = true,
    isEnabled: Boolean = true,
    isFirst: Boolean = false,
    state: String? = null,
    badge: String? = null,
) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Below),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        modifier = modifier,
        enableUserInput = !LocalKeyFocus.current.isTelevision,
    ) {
        Box {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    // Without a background it is part of a row, whose edge would cut it off.
                    .focusHighlight(isFirst, scale = if (isFilled) 1.1f else 1f)
                    .size(48.dp)
                    .focusShape(Corners.full)
                    .background(if (isFilled) MaterialTheme.colorScheme.surfaceContainerHighest else Color.Transparent)
                    .clickable(
                        interactionSource = null,
                        indication = ripple(focusRingShape = Corners.full),
                        role = Role.Button,
                        onClick = { if (isEnabled) onClick() },
                    ).semantics {
                        contentDescription = label
                        if (state != null) stateDescription = state
                        if (!isEnabled) disabled()
                    },
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(24.dp).alpha(if (isEnabled) 1f else 0.4f),
                )
            }
            if (badge != null) {
                Badge(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.align(Alignment.TopEnd).clearAndSetSemantics {},
                ) { Text(badge) }
            }
        }
    }
}
