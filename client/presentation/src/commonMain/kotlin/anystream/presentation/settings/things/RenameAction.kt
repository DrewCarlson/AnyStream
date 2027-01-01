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
package anystream.presentation.settings.things

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.api.RenameScope
import anystream.presentation.collection.canEditCollections
import anystream.presentation.rename.rememberRenameBrowser

@Composable
internal fun ThingPage.withRenameAction(
    client: AnyStreamClient,
    library: LibraryId,
    kind: MediaKind,
    label: String = "Rename files",
): ThingPage {
    if (kind !in setOf(MediaKind.MOVIE, MediaKind.TV) || !client.canEditCollections()) return this
    var open by remember(library) { mutableStateOf(false) }
    val action = ThingAction("rename", label, icon = "pencil") { open = true }
    val group = ThingGroup(null, null, listOf(ThingRow.Run(action)))
    return copy(
        groups = if (groups.isEmpty()) groups else groups + group,
        actions = listOf(action) + actions,
        rename = if (open) rememberRenameBrowser(client, RenameScope(library)) { open = false } else null,
    )
}
