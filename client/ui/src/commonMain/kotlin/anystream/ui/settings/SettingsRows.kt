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
package anystream.ui.settings

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.takesFocus

@Composable
internal fun SettingsHeading(
    text: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier
            .padding(horizontal = Space.m, vertical = Space.xs)
            .semantics { heading() },
    )
}

/** Of every row with one line, longer ones grow. */
internal val ROW_HEIGHT = 56.dp

/**
 * Rows that belong together.
 *
 * @param title null when the rows explain themselves.
 * @param description what they have in common, so that the rows don't have to tell it again.
 */
@Composable
internal fun SettingsGroup(
    title: String?,
    modifier: Modifier = Modifier,
    description: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = Space.m)) {
        if (title != null) SettingsHeading(title)
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.m).padding(bottom = Space.xs),
            )
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.m)
                .clip(Corners.medium)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            content = content,
        )
    }
}

/**
 * Opens another screen or dialog.
 *
 * @param value what is chosen there.
 * @param badge how much is new there.
 */
@Composable
internal fun NavigationRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    description: String? = null,
    value: String? = null,
    badge: String? = null,
    isFirst: Boolean = false,
) {
    SettingsRow(
        label = label,
        description = description,
        isEnabled = true,
        icon = icon,
        modifier = modifier.keepsFocus(isFirst).focusShape(Corners.medium).clickable(role = Role.Button, onClick = onClick),
    ) {
        value?.let { RowValue(it) }
        badge?.let { Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = Color.White) { Text(it) } }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Does something at once, or after a question. */
@Composable
internal fun ActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
) {
    SettingsRow(
        label = label,
        description = null,
        isEnabled = true,
        icon = icon,
        modifier = modifier.keepsFocus().focusShape(Corners.medium).clickable(role = Role.Button, onClick = onClick),
    ) {}
}

/** Shows or hides what follows it, like a form that is rarely needed. */
@Composable
internal fun ExpandableRow(
    label: String,
    isExpanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    value: String? = null,
    isFirst: Boolean = false,
) {
    SettingsRow(
        label = label,
        description = null,
        isEnabled = true,
        modifier = modifier
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (isExpanded) "Expanded" else "Collapsed" },
    ) {
        value?.let { RowValue(it) }
        val turn = animateFloatAsState(if (isExpanded) 180f else 0f, if (prefersReducedMotion()) snap() else Motion.enter())
        Icon(
            imageVector = Icons.Rounded.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.graphicsLayer { rotationZ = turn.value },
        )
    }
}

/** The place of rows that are still loaded. */
@Composable
internal fun LoadingRows(count: Int) {
    Skeleton {
        Column {
            repeat(count) {
                Row(
                    modifier = Modifier.fillMaxWidth().height(ROW_HEIGHT).padding(horizontal = Space.m),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SkeletonBox(Modifier.width(160.dp).height(Space.m))
                    SkeletonBox(Modifier.width(64.dp).height(Space.m))
                }
            }
        }
    }
}

/**
 * Shows the name of [selected] and opens a dialog with all [options].
 *
 * @param isEnabled a remote control can still select it otherwise, or the focus would jump away while a change is saved.
 */
@Composable
internal fun <T> ChoiceRow(
    label: String,
    description: String?,
    options: List<Pair<T, String>>,
    selected: T,
    isEnabled: Boolean,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    var isChoosing by rememberSaveable { mutableStateOf(false) }
    val selectedIndex = options.indexOfFirst { (value, _) -> value == selected }
    SettingsRow(
        label = label,
        description = description,
        isEnabled = isEnabled,
        modifier = modifier
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .clickable(
                enabled = isEnabled || LocalKeyFocus.current.isShown,
                onClickLabel = "Change",
                role = Role.Button,
                onClick = { if (isEnabled) isChoosing = true },
            ).semantics { if (!isEnabled) disabled() },
    ) {
        RowValue(options.getOrNull(selectedIndex)?.second.orEmpty())
    }
    if (isChoosing) {
        AlertDialog(
            onDismissRequest = { isChoosing = false },
            modifier = Modifier.arrowKeys(),
            title = { Text(label) },
            text = {
                LazyColumn(
                    state = rememberLazyListState(initialFirstVisibleItemIndex = selectedIndex.coerceAtLeast(0)),
                    modifier = Modifier.selectableGroup(),
                ) {
                    items(options) { (value, name) ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .takesFocus(value == selected)
                                .focusShape(Corners.small)
                                .selectable(selected = value == selected, role = Role.RadioButton) {
                                    isChoosing = false
                                    onSelect(value)
                                }.heightIn(min = 48.dp),
                            horizontalArrangement = Arrangement.spacedBy(Space.s),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(selected = value == selected, onClick = null)
                            Text(name, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { isChoosing = false }) { Text("Cancel") }
            },
        )
    }
}

@Composable
internal fun ToggleRow(
    label: String,
    description: String?,
    isChecked: Boolean,
    isEnabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    SettingsRow(
        label = label,
        description = description,
        isEnabled = isEnabled,
        modifier = modifier
            .keepsFocus(isFirst)
            .focusShape(Corners.medium)
            .toggleable(
                value = isChecked,
                enabled = isEnabled || LocalKeyFocus.current.isShown,
                role = Role.Switch,
                onValueChange = { if (isEnabled) onCheckedChange(it) },
            ).semantics { if (!isEnabled) disabled() },
    ) {
        Switch(checked = isChecked, onCheckedChange = null, enabled = isEnabled)
    }
}

@Composable
private fun RowValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.End,
        modifier = Modifier.widthIn(max = 160.dp),
    )
}

/** @param control at the end of the row. */
@Composable
internal fun SettingsRow(
    label: String,
    description: String?,
    isEnabled: Boolean,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    control: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = ROW_HEIGHT)
            .padding(horizontal = Space.m, vertical = Space.s)
            .alpha(if (isEnabled) 1f else 0.5f),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.titleMedium)
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        control()
    }
}
