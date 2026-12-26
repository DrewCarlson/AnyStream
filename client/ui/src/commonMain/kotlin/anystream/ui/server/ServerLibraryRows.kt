/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import anystream.presentation.server.ServerLibrary
import anystream.presentation.server.ServerScreenModel
import anystream.ui.settings.InfoRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage

@Composable
internal fun LibraryRows(model: ServerScreenModel.Libraries) {
    val libraries = model.libraries
    SettingsGroup(title = null) {
        if (libraries == null && !model.hasFailed) LoadingRows(count = 3)
        libraries.orEmpty().forEachIndexed { index, library ->
            LibraryRow(library, onScan = { model.onScan(library.id) }, isFirst = index == 0)
        }
        if (model.hasFailed) RetryMessage("Couldn't load your libraries.", model.onRetry, isFirst = libraries == null)
    }
    model.scans?.let { scans ->
        SettingsGroup("Recent scans") {
            scans.forEach { scan -> InfoRow(scan.title, listOf(scan.result), problem = scan.problem) }
            if (scans.isEmpty()) SettingsMessage("No recent scans")
        }
    }
}

@Composable
private fun LibraryRow(
    library: ServerLibrary,
    onScan: () -> Unit,
    isFirst: Boolean,
) {
    InfoRow(
        title = library.name,
        details = listOfNotNull(library.status, library.skippedFiles),
        problem = when (library.problemCount) {
            0 -> null
            1 -> "1 file needs attention"
            else -> "${library.problemCount} files need attention"
        },
        isFirst = isFirst,
    ) {
        if (!library.isScanning) {
            TextButton(onClick = onScan, modifier = Modifier.semantics { contentDescription = "Scan ${library.name}" }) { Text("Scan") }
        }
    }
}
