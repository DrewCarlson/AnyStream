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
package anystream.ui.settings.pages

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import anystream.models.api.HomeRow
import anystream.presentation.home.move
import anystream.presentation.home.withDefaults
import anystream.presentation.settings.HomeSettingsScreenModel
import anystream.ui.components.ActionMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.forms.FormIconButton
import anystream.ui.forms.PressSurface
import anystream.ui.forms.SwitchMark
import anystream.ui.forms.detailColor
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.navigationBarHeight
import kotlin.math.roundToInt

/** Which rows the home screen has, and in which order. Every change is applied at once. */
@Composable
internal fun HomeRowItems(model: HomeSettingsScreenModel) {
    when (model) {
        HomeSettingsScreenModel.Loading -> {
            LoadingRows(count = 5)
        }

        is HomeSettingsScreenModel.LoadingFailed -> {
            val onRetry = model.onRetry
            if (onRetry == null) SettingsMessage(model.message) else RetryMessage(model.message, onRetry, isFirst = true)
        }

        is HomeSettingsScreenModel.Loaded -> {
            LoadedRows(model)
        }
    }
}

/** A row that is moved with its handle. The others make room for it at once, but it is only saved when it is released. */
@Stable
private class HomeRowDrag {
    var rows: List<HomeRow>? by mutableStateOf(null)
        private set
    var id: String? by mutableStateOf(null)
        private set

    /** From the place that the row has by now. */
    var offset by mutableFloatStateOf(0f)
        private set
    var height by mutableIntStateOf(0)

    fun start(
        id: String,
        rows: List<HomeRow>,
    ) {
        this.id = id
        this.rows = rows
        offset = 0f
    }

    fun moveBy(distance: Float) {
        val current = rows ?: return
        val index = current.indexOfFirst { it.id == id }
        if (index < 0 || height == 0) return
        offset += distance
        val target = (index + (offset / height).roundToInt()).coerceIn(current.indices)
        rows = current.move(index, target - index)
        offset -= (target - index) * height
    }

    fun stop(): List<HomeRow>? {
        val moved = rows
        rows = null
        id = null
        offset = 0f
        return moved
    }
}

@Composable
private fun LoadedRows(model: HomeSettingsScreenModel.Loaded) {
    val saved = remember(model.rows) { model.rows.withDefaults() }
    val drag = remember { HomeRowDrag() }
    val rows = drag.rows ?: saved
    val currentSaved by rememberUpdatedState(saved)
    val onRowsChange by rememberUpdatedState(model.onRowsChange)
    // The focus must not follow when another row becomes the first one.
    val initialId = remember { saved.firstOrNull()?.id }
    var movedId by remember { mutableStateOf<String?>(null) }

    rows.forEachIndexed { index, row ->
        key(row.id) {
            val place = remember { BringIntoViewRequester() }
            // The page also scrolls behind the bar at the bottom.
            val coveredHeight = with(LocalDensity.current) { (navigationBarHeight() + Space.l).toPx() }
            LaunchedEffect(index) {
                if (movedId != row.id) return@LaunchedEffect
                // It is measured at its new place first.
                withFrameNanos {}
                place.bringIntoView(Rect(0f, 0f, 1f, drag.height + coveredHeight))
            }

            fun move(step: Int) {
                movedId = row.id
                onRowsChange(rows.move(index, step))
            }
            val isDragged = drag.id == row.id
            Row(
                modifier = Modifier
                    .bringIntoViewRequester(place)
                    .zIndex(if (isDragged) 1f else 0f)
                    .graphicsLayer { translationY = if (isDragged) drag.offset else 0f }
                    .background(if (isDragged) colors.surfaceContainerHighest else Color.Transparent)
                    .onSizeChanged { drag.height = it.height }
                    .fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val isTelevision = LocalKeyFocus.current.isTelevision
                if (!isTelevision) {
                    Handle(
                        title = row.title,
                        actions = MenuGroup(
                            MenuAction("Move up", Icons.Rounded.KeyboardArrowUp) { move(-1) }.takeIf { index > 0 },
                            MenuAction("Move down", Icons.Rounded.KeyboardArrowDown) { move(1) }.takeIf { index < rows.lastIndex },
                        ),
                        modifier = Modifier.pointerInput(row.id) {
                            detectDragGestures(
                                onDragStart = { drag.start(row.id, currentSaved) },
                                onDrag = { change, amount ->
                                    change.consume()
                                    drag.moveBy(amount.y)
                                },
                                onDragEnd = { drag.stop()?.takeIf { it != currentSaved }?.let(onRowsChange) },
                                onDragCancel = { drag.stop() },
                            )
                        },
                    )
                }
                ShownSwitch(row, isFirst = row.id == initialId) { isShown ->
                    onRowsChange(rows.map { if (it.id == row.id) it.copy(isHidden = !isShown) else it })
                }
                if (isTelevision) {
                    FormIconButton(
                        icon = Icons.Rounded.KeyboardArrowUp,
                        label = "Move ${row.title} up",
                        onClick = { move(-1) },
                        isEnabled = index > 0,
                        modifier = Modifier.keepsFocus(),
                    )
                    FormIconButton(
                        icon = Icons.Rounded.KeyboardArrowDown,
                        label = "Move ${row.title} down",
                        onClick = { move(1) },
                        isEnabled = index < rows.lastIndex,
                        modifier = Modifier.keepsFocus(),
                    )
                }
                // The others can only be hidden.
                if (row.isPinned) {
                    FormIconButton(
                        icon = Icons.Rounded.Close,
                        label = "Remove ${row.title}",
                        onClick = { onRowsChange(rows - row) },
                        modifier = Modifier.keepsFocus(),
                    )
                }
            }
            RowLine()
        }
    }
    // Without anything to restore it stays, so that it doesn't take the focus with it.
    OpenRow("Restore defaults", onClick = { model.onReset?.invoke() }, isEnabled = model.onReset != null, end = null)
}

@Composable
private fun RowScope.ShownSwitch(
    row: HomeRow,
    isFirst: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val isTelevision = LocalKeyFocus.current.isTelevision
    PressSurface(
        pressModifier = Modifier.toggleable(value = !row.isHidden, role = Role.Switch, onValueChange = onChange),
        modifier = Modifier.weight(1f).keepsFocus(isFirst),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = settingRowHeight)
                .padding(start = if (isTelevision) Space.m else Space.xxs, end = Space.m),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = row.title,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SwitchMark(!row.isHidden)
        }
    }
}

/** Moves the row with a finger or mouse, and with a menu for everybody else. */
@Suppress("ktlint:compose:modifier-not-used-at-root")
@Composable
private fun Handle(
    title: String,
    actions: MenuGroup,
    modifier: Modifier = Modifier,
) {
    var isOpen by remember { mutableStateOf(false) }
    Box {
        Box(
            modifier = Modifier
                .keepsFocus()
                .focusShape(MaterialTheme.shapes.small)
                .clickable(role = Role.Button) { isOpen = true }
                .semantics { contentDescription = "Move $title" }
                .then(modifier)
                .size(48.dp),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.DragIndicator, contentDescription = null, tint = detailColor) }
        if (isOpen) ActionMenu(listOf(actions), onDismiss = { isOpen = false }, title = title)
    }
}
