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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import anystream.presentation.server.ServerFilesKind
import anystream.presentation.server.ServerFilesRow
import anystream.presentation.server.SettingLink
import anystream.presentation.server.StorageModel
import anystream.ui.components.DeleteDialog
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.RoundIconButton
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Space

/** The disks, the libraries and what the server made itself. */
@Composable
internal fun StorageSummaryRows(
    model: StorageModel,
    modifier: Modifier = Modifier,
) {
    val summary = model.summary
    Column(modifier) {
        SettingsGroup("Disks") {
            if (summary == null && !model.hasFailed) LoadingRows(count = 2)
            summary?.disks.orEmpty().forEachIndexed { index, disk ->
                InfoRow(disk.title, disk.details, problem = disk.problem, isFirst = index == 0, share = disk.usedShare)
            }
            if (model.hasFailed) RetryMessage("Couldn't load the storage details.", model.onRetry, isFirst = summary == null)
        }
        if (summary != null) {
            SettingsGroup("Libraries", description = "Sizes are from the last scan.") {
                summary.libraries.forEach { library ->
                    InfoRow(library.name, listOf(library.details), share = library.share)
                }
                if (summary.libraries.isEmpty()) SettingsMessage("No libraries", Modifier.padding(vertical = Space.xs))
            }
            ServerFiles(summary.serverFiles, model.onDeleteServerFiles, model.onSettingClicked)
        }
    }
}

@Composable
private fun ServerFiles(
    rows: List<ServerFilesRow>,
    onDelete: (ServerFilesKind) -> Unit,
    onSettingClick: (SettingLink) -> Unit,
) {
    var deleted by remember { mutableStateOf<ServerFilesKind?>(null) }
    SettingsGroup("Generated files", description = "Deleting these doesn't affect your media files.") {
        rows.forEach { row ->
            InfoRow(row.kind.title, row.details) {
                OverflowMenu(
                    groups = listOf(
                        MenuGroup(row.link?.let { link -> MenuAction(link.title, Icons.Rounded.Settings) { onSettingClick(link) } }),
                        MenuGroup(
                            MenuAction(
                                "Delete all",
                                Icons.Rounded.Delete,
                                isDestructive = true,
                            ) { deleted = row.kind }.takeIf { row.canDelete },
                        ),
                    ),
                    label = "More for ${row.kind.title}",
                    title = row.kind.title,
                    isFilled = false,
                )
            }
        }
    }
    deleted?.let { kind ->
        DeleteDialog(
            name = "all ${kind.title.replaceFirstChar(Char::lowercase)}",
            text = kind.consequence,
            onDelete = { onDelete(kind) },
            onDismiss = { deleted = null },
        )
    }
}
