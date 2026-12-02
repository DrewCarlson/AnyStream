/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.home

import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.api.HomeRow
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.move
import anystream.ui.components.BottomSheet
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus
import anystream.ui.video.focusBorder

/** @param isFirst when nothing else on the screen can take the focus. */
@Composable
internal fun HomeActions(
    model: HomeScreenModel.Loaded,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) {
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    Row(
        // From a wide card below, the second button can be the nearer one.
        modifier = modifier.focusRestorer(first).focusGroup().padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val onPlay = model.onPlaySomething
        if (onPlay != null) {
            ActionButton("Play something", Icons.Default.Shuffle, onClick = onPlay, Modifier.focusRequester(first), isFirst)
        }
        ActionButton(
            label = "Customize",
            icon = Icons.Default.Tune,
            onClick = { isSheetOpen = true },
            modifier = if (onPlay == null) Modifier.focusRequester(first) else Modifier,
        )
    }
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            HomeRowsSheet(model.rows, model.onRowsChange, onDone = { isSheetOpen = false })
        }
    }
}

@Composable
private fun ActionButton(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    TextButton(
        onClick = onClick,
        modifier = modifier.keepsFocus(isFirst).focusBorder(CircleShape),
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
        Text(label)
    }
}

/** Every change is applied at once, the button only leads back. */
@Composable
private fun HomeRowsSheet(
    rows: List<HomeRow>,
    onRowsChange: (List<HomeRow>) -> Unit,
    onDone: () -> Unit,
) {
    // The focus must not follow when another row becomes the first one.
    val initialId = remember { rows.firstOrNull()?.id }
    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        Text(
            text = "Rows of your home screen",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(horizontal = 8.dp).padding(bottom = 8.dp).semantics { heading() },
        )
        rows.forEachIndexed { index, row ->
            key(row.id) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .takesFocus(row.id == initialId)
                            .focusBorder(RoundedCornerShape(8.dp))
                            .toggleable(value = !row.isHidden, role = Role.Switch) { isShown ->
                                onRowsChange(rows.map { if (it.id == row.id) it.copy(isHidden = !isShown) else it })
                            }.padding(horizontal = 8.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(row.title, modifier = Modifier.weight(1f))
                        Switch(checked = !row.isHidden, onCheckedChange = null)
                    }
                    MoveButton("Move ${row.title} up", Icons.Default.KeyboardArrowUp, isEnabled = index > 0) {
                        onRowsChange(rows.move(index, -1))
                    }
                    MoveButton("Move ${row.title} down", Icons.Default.KeyboardArrowDown, isEnabled = index < rows.lastIndex) {
                        onRowsChange(rows.move(index, 1))
                    }
                }
            }
        }
        TextButton(
            onClick = onDone,
            modifier = Modifier.align(Alignment.End).focusBorder(CircleShape),
        ) { Text("Done") }
    }
}

/** Stays focusable at the end of the list, otherwise a remote control or keyboard would lose its place there. */
@Composable
private fun MoveButton(
    label: String,
    icon: ImageVector,
    isEnabled: Boolean,
    onClick: () -> Unit,
) {
    IconButton(
        onClick = { if (isEnabled) onClick() },
        modifier = Modifier
            .focusBorder(CircleShape)
            .semantics { if (!isEnabled) disabled() },
    ) {
        Icon(icon, contentDescription = label, modifier = Modifier.alpha(if (isEnabled) 1f else 0.3f))
    }
}
