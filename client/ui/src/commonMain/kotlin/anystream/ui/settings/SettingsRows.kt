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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material3.Badge
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import anystream.models.api.SettingOption
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.forms.FormFrame
import anystream.ui.forms.OptionList
import anystream.ui.forms.PressSurface
import anystream.ui.forms.SwitchMark
import anystream.ui.forms.detailColor
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion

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

/** Where the text of rows with an icon starts. */
internal val ICON_LINE = 54.dp

/** Of every row with one line, longer ones grow. */
internal val ROW_HEIGHT = 60.dp
private val TELEVISION_ROW_HEIGHT = 46.dp

/**
 * Rows that belong together.
 *
 * @param title null when the rows explain themselves.
 * @param description what they have in common, so that the rows don't have to tell it again.
 * @param lineStart where the text of the rows starts, with it the lines between them.
 */
@Composable
internal fun SettingsGroup(
    title: String?,
    modifier: Modifier = Modifier,
    description: String? = null,
    topSpace: Dp = Space.m,
    lineStart: Dp = Space.m,
    content: @Composable () -> Unit,
) {
    Column(modifier.fillMaxWidth().padding(top = topSpace)) {
        if (title != null) SettingsHeading(title)
        if (description != null) {
            Text(
                text = description,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = Space.m).padding(bottom = Space.xs),
            )
        }
        LinedRows(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.m)
                .clip(Corners.medium)
                .background(MaterialTheme.colorScheme.surfaceContainer),
            lineStart = lineStart,
            content = content,
        )
    }
}

/** Below each other with a line between two of them. What is empty has none. */
@Composable
private fun LinedRows(
    lineStart: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var lines by remember { mutableStateOf(emptyList<Int>()) }
    val color = MaterialTheme.colorScheme.outlineVariant
    Layout(
        content = content,
        modifier = modifier.drawBehind {
            val width = 1.dp.toPx()
            val start = lineStart.toPx()
            val isLeftToRight = layoutDirection == LayoutDirection.Ltr
            lines.forEach { y ->
                drawLine(
                    color = color,
                    start = Offset(if (isLeftToRight) start else 0f, y - width / 2),
                    end = Offset(if (isLeftToRight) size.width else size.width - start, y - width / 2),
                    strokeWidth = width,
                )
            }
        },
    ) { measurables, constraints ->
        val rows = measurables.map { it.measure(constraints.copy(minHeight = 0, maxHeight = Constraints.Infinity)) }
        val shown = rows.filter { it.height > 0 }
        layout(rows.maxOfOrNull { it.width } ?: constraints.minWidth, shown.sumOf { it.height }) {
            var y = 0
            lines = shown.dropLast(1).map {
                y += it.height
                y
            }
            y = 0
            rows.forEach {
                it.placeRelative(0, y)
                y += it.height
            }
        }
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
    isDescriptionLoading: Boolean = false,
    isFirst: Boolean = false,
) {
    PressSurface(
        modifier = modifier.keepsFocus(isFirst),
        pressModifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        shape = Corners.medium,
    ) {
        SettingsRow(label, description, isEnabled = true, icon = icon, isDescriptionLoading = isDescriptionLoading) {
            value?.let { RowValue(it) }
            badge?.let { Badge(containerColor = MaterialTheme.colorScheme.primary, contentColor = Color.White) { Text(it) } }
            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null, tint = detailColor)
        }
    }
}

/** Does something at once, or after a question. */
@Composable
internal fun ActionRow(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    isFirst: Boolean = false,
) {
    PressSurface(
        modifier = modifier.keepsFocus(isFirst),
        pressModifier = Modifier.clickable(role = Role.Button, onClick = onClick),
        shape = Corners.medium,
    ) {
        SettingsRow(label, description = null, isEnabled = true, icon = icon) {}
    }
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
    PressSurface(
        pressModifier = Modifier
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = if (isExpanded) "Expanded" else "Collapsed" },
        modifier = modifier.keepsFocus(isFirst),
        shape = Corners.medium,
    ) {
        SettingsRow(label, description = null, isEnabled = true) {
            value?.let { RowValue(it) }
            val turn = animateFloatAsState(if (isExpanded) 180f else 0f, if (prefersReducedMotion()) snap() else Motion.enter())
            Icon(
                imageVector = Icons.Rounded.KeyboardArrowDown,
                contentDescription = null,
                tint = detailColor,
                modifier = Modifier.graphicsLayer { rotationZ = turn.value },
            )
        }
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
 * Shows the name of [selected] and opens all [options].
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
    PressSurface(
        pressModifier = Modifier
            .clickable(
                enabled = isEnabled || LocalKeyFocus.current.isShown,
                onClickLabel = "Change",
                role = Role.Button,
                onClick = { if (isEnabled) isChoosing = true },
            ).semantics { if (!isEnabled) disabled() },
        modifier = modifier.keepsFocus(isFirst),
        shape = Corners.medium,
    ) {
        SettingsRow(label, description, isEnabled) { RowValue(options.getOrNull(selectedIndex)?.second.orEmpty()) }
    }
    if (isChoosing) {
        FormFrame(
            title = label,
            mainText = null,
            onMain = {},
            onClose = { isChoosing = false },
            hasChanges = false,
            isBusy = false,
            isLow = true,
        ) {
            OptionList(
                options = options.mapIndexed { index, (_, name) -> SettingOption("$index", name) },
                selected = "$selectedIndex",
                onChoose = {
                    isChoosing = false
                    onSelect(options[it.toInt()].first)
                },
            )
        }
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
    PressSurface(
        pressModifier = Modifier
            .toggleable(
                value = isChecked,
                enabled = isEnabled || LocalKeyFocus.current.isShown,
                role = Role.Switch,
                onValueChange = { if (isEnabled) onCheckedChange(it) },
            ).semantics { if (!isEnabled) disabled() },
        modifier = modifier.keepsFocus(isFirst),
        shape = Corners.medium,
    ) {
        SettingsRow(label, description, isEnabled) { SwitchMark(isChecked) }
    }
}

@Composable
private fun RowValue(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = detailColor,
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
    isDescriptionLoading: Boolean = false,
    control: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = if (LocalKeyFocus.current.isTelevision) TELEVISION_ROW_HEIGHT else ROW_HEIGHT)
            .padding(horizontal = Space.m, vertical = 10.dp)
            .alpha(if (isEnabled) 1f else 0.5f),
        horizontalArrangement = Arrangement.spacedBy(Space.m),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = detailColor, modifier = Modifier.size(22.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (description != null) {
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = detailColor,
                )
            } else if (isDescriptionLoading) {
                Box(contentAlignment = Alignment.CenterStart) {
                    // As high as the text that takes its place.
                    Text("", style = MaterialTheme.typography.bodyMedium)
                    Skeleton { SkeletonBox(Modifier.width(96.dp).height(12.dp)) }
                }
            }
        }
        control()
    }
}
