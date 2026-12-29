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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.ui.forms.PressSurface
import anystream.ui.forms.detailColor
import anystream.ui.forms.problemColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize

/**
 * @param isSelected null when it isn't a choice.
 * @param isDestructive for what can't be undone. It belongs to the last group.
 * @param detail one line below the label, for choices that need more than a name.
 */
internal class MenuAction(
    val label: String,
    val icon: ImageVector? = null,
    val isSelected: Boolean? = null,
    val isDestructive: Boolean = false,
    val detail: String? = null,
    val onClick: () -> Unit,
)

/** Actions that belong together, with a line between this and the next group. */
internal class MenuGroup(
    val actions: List<MenuAction>,
    val title: String? = null,
) {
    constructor(vararg actions: MenuAction?) : this(actions.filterNotNull())
}

/**
 * The button for everything that isn't needed often. It is only there when one of the [groups] has an action.
 *
 * @param icon for a menu of its own, like the order of a list. [state] is what is chosen there, and [badge] a short
 * text at its corner.
 */
@Composable
internal fun OverflowMenu(
    groups: List<MenuGroup>,
    modifier: Modifier = Modifier,
    label: String = "More",
    title: String? = null,
    isFilled: Boolean = true,
    isFirst: Boolean = false,
    icon: ImageVector = Icons.Rounded.MoreVert,
    state: String? = null,
    badge: String? = null,
) {
    if (groups.all { it.actions.isEmpty() }) return
    var isOpen by rememberSaveable { mutableStateOf(false) }
    Box(modifier) {
        RoundIconButton(icon, label, onClick = { isOpen = true }, isFilled = isFilled, isFirst = isFirst, state = state, badge = badge)
        if (isOpen) ActionMenu(groups, onDismiss = { isOpen = false }, title = title)
    }
}

/**
 * A sheet on phones, otherwise a menu at the box that contains it.
 *
 * @param title of the sheet, a menu is next to what it belongs to.
 */
@Composable
internal fun ActionMenu(
    groups: List<MenuGroup>,
    onDismiss: () -> Unit,
    title: String? = null,
) {
    if (windowSize == WindowSize.COMPACT) {
        MenuSheet(groups, onDismiss, title)
    } else {
        DropdownMenu(
            expanded = true,
            onDismissRequest = onDismiss,
            modifier = Modifier.widthIn(min = 220.dp),
            // Lighter on TVs, where the shadow can't be seen from the sofa.
            containerColor = if (LocalKeyFocus.current.isTelevision) {
                MaterialTheme.colorScheme.surfaceContainerHighest
            } else {
                MenuDefaults.containerColor
            },
        ) {
            MenuContent(groups, onDismiss)
        }
    }
}

/** At the right of TVs, where a menu opens while OK is held. */
@Composable
internal fun MenuSheet(
    groups: List<MenuGroup>,
    onDismiss: () -> Unit,
    title: String?,
    description: String? = null,
) {
    BottomSheet(onDismiss) {
        if (title != null) SheetTitle(title, description)
        MenuContent(groups, onDismiss)
    }
}

@Composable
private fun MenuContent(
    groups: List<MenuGroup>,
    onDismiss: () -> Unit,
) {
    val shownGroups = groups.filter { it.actions.isNotEmpty() }
    val actions = shownGroups.flatMap(MenuGroup::actions)
    val firstFocus = actions.firstOrNull { it.isSelected == true } ?: actions.firstOrNull()
    shownGroups.forEachIndexed { index, group ->
        if (index > 0) HorizontalDivider(Modifier.padding(vertical = Space.xxs))
        if (group.title != null) {
            Text(
                text = group.title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.l, vertical = Space.xs).semantics { heading() },
            )
        }
        group.actions.forEach { action ->
            MenuRow(
                label = action.label,
                icon = action.icon,
                isSelected = action.isSelected,
                isDestructive = action.isDestructive,
                detail = action.detail,
                onClick = {
                    onDismiss()
                    action.onClick()
                },
                modifier = Modifier.takesFocus(action === firstFocus),
            )
        }
    }
}

/** @param isEnabled a disabled row does nothing, but keeps the focus. */
@Composable
internal fun MenuRow(
    label: String,
    icon: ImageVector?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSelected: Boolean? = null,
    isDestructive: Boolean = false,
    detail: String? = null,
    isEnabled: Boolean = true,
) {
    val onPress = { if (isEnabled) onClick() }
    val pressable = if (isSelected == null) {
        Modifier.clickable(role = Role.Button, onClick = onPress)
    } else {
        Modifier.selectable(selected = isSelected, role = Role.RadioButton, onClick = onPress)
    }
    PressSurface(
        modifier = modifier.fillMaxWidth(),
        pressModifier = pressable.semantics { if (!isEnabled) disabled() },
        shape = Corners.small,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .alpha(if (isEnabled) 1f else 0.5f)
                .heightIn(min = 48.dp)
                .padding(horizontal = Space.l, vertical = Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) Icon(icon, contentDescription = null, tint = if (isDestructive) problemColor else detailColor)
            Column(Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (isDestructive) problemColor else Color.Unspecified,
                )
                if (detail != null) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = detailColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (isSelected == true) Icon(Icons.Rounded.Check, contentDescription = null)
        }
    }
}
