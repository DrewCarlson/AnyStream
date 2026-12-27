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
package anystream.ui.server

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import anystream.presentation.server.ScheduleRow
import anystream.presentation.server.SchedulesModel
import anystream.presentation.server.SettingLink
import anystream.presentation.server.rememberNow
import anystream.ui.components.ActionMenu
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.InfoRow
import anystream.ui.settings.ROW_HEIGHT
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.WindowSize
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.rememberClockTime
import anystream.ui.util.windowSize

/** What the server does regularly. On phones it is closed at first, as everything else is more interesting. */
@Composable
internal fun ScheduleRows(
    model: SchedulesModel,
    onSettingClick: (SettingLink) -> Unit,
) {
    val rows = model.rows
    if (rows == null) {
        if (model.hasFailed) SettingsGroup(SchedulesModel.TITLE) { RetryMessage(SchedulesModel.FAILED, model.onRetry) }
        return
    }
    if (rows.isEmpty()) return
    val startsOpen = windowSize != WindowSize.COMPACT
    var isOpen by rememberSaveable { mutableStateOf(startsOpen) }
    SettingsGroup(title = null) {
        ExpandableRow("${SchedulesModel.TITLE} (${rows.size})", isOpen, onClick = { isOpen = !isOpen })
        if (isOpen) rows.forEach { row -> key(row.id) { ScheduledTaskRow(row, onSettingClick) } }
    }
}

@Composable
private fun ScheduledTaskRow(
    row: ScheduleRow,
    onSettingClick: (SettingLink) -> Unit,
) {
    val text = row.text(rememberNow(), formatTime = rememberClockTime())
    val run = row.onStart?.let { MenuAction(SchedulesModel.RUN, Icons.Rounded.PlayArrow, onClick = it) }
    val change = row.link?.let { link -> MenuAction(link.title, Icons.Rounded.Schedule) { onSettingClick(link) } }
    if (run == null && change == null) {
        InfoRow(row.title, listOf(text), problem = row.problem)
        return
    }
    var isMenuOpen by rememberSaveable { mutableStateOf(false) }
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    Box {
        Row(
            modifier = Modifier
                .keepsFocus()
                .focusShape(Corners.medium)
                .clickable(onClickLabel = "Show actions", role = Role.Button, onClick = { isMenuOpen = true })
                .fillMaxWidth()
                .heightIn(min = ROW_HEIGHT)
                .padding(horizontal = Space.m, vertical = Space.s),
            horizontalArrangement = Arrangement.spacedBy(Space.m),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(row.title, style = MaterialTheme.typography.bodyLarge)
                Text(text, style = MaterialTheme.typography.bodyMedium, color = secondary)
                row.problem?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error) }
            }
            Icon(Icons.Rounded.MoreVert, contentDescription = null, tint = secondary)
        }
        if (isMenuOpen) ActionMenu(listOf(MenuGroup(run, change)), onDismiss = { isMenuOpen = false }, title = row.title)
    }
}
