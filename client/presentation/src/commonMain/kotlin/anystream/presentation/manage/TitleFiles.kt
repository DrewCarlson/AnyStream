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
package anystream.presentation.manage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.presentation.collection.canEditCollections
import anystream.presentation.media.FileModel
import anystream.presentation.media.toFileModel
import kotlinx.coroutines.CancellationException

/** The files of titles whose page doesn't list them. */
data class TitleFiles(
    val onShow: (ManagedTitle) -> Unit = {},
    /** What is shown at the moment. */
    val shown: TitleFilesModel? = null,
)

data class TitleFilesModel(
    val title: String,
    /** Null until they are loaded. */
    val files: List<FileModel>? = null,
    /** Null unless loading has failed. */
    val onRetry: (() -> Unit)? = null,
    /** Whether the user can open the page of a file. */
    val canManage: Boolean = false,
    val onClose: () -> Unit = {},
)

@Composable
fun produceTitleFiles(client: AnyStreamClient): TitleFiles {
    var title by remember { mutableStateOf<ManagedTitle?>(null) }
    val canManage = client.canEditCollections()
    return TitleFiles(
        onShow = { title = it },
        shown = title?.let { shown -> key(shown.id) { loadFiles(client, shown, canManage, onClose = { title = null }) } },
    )
}

@Composable
private fun loadFiles(
    client: AnyStreamClient,
    title: ManagedTitle,
    canManage: Boolean,
    onClose: () -> Unit,
): TitleFilesModel {
    var attempt by remember { mutableIntStateOf(0) }
    var files by remember { mutableStateOf<List<FileModel>?>(null) }
    var hasFailed by remember { mutableStateOf(false) }
    LaunchedEffect(attempt) {
        hasFailed = false
        try {
            val loaded = client.library.getFiles(title.id)
            files = loaded.files.map { it.toFileModel(loaded.streamEncodings[it.id].orEmpty()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            hasFailed = true
        }
    }
    return TitleFilesModel(title.title, files, { attempt += 1 }.takeIf { hasFailed }, canManage, onClose)
}
