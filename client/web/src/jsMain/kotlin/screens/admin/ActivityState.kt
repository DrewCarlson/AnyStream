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
package anystream.screens.admin

import androidx.compose.runtime.*
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.activeScan
import anystream.components.activity.rememberActivityPager
import anystream.models.Permission
import anystream.models.api.FolderListView
import anystream.models.api.LibraryFoldersView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription

class ActivityState {
    val foldersByLibrary = mutableStateListOf<LibraryFoldersView>()
    var loading by mutableStateOf(true)
    var failed by mutableStateOf(false)
    val foldersTotal: Int get() = foldersByLibrary.sumOf { it.folders.size }
    val activeFolderCount: Int get() = foldersByLibrary.sumOf { lib -> lib.folders.count { it.activeScan != null } }

    suspend fun refresh(client: AnyStreamClient) {
        loading = true
        try {
            val folders = client.activity.listFolders().libraries
            foldersByLibrary.clear()
            foldersByLibrary.addAll(folders)
            failed = false
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        } finally {
            loading = false
        }
    }
}

@Composable
fun rememberActivityState(client: AnyStreamClient): ActivityState {
    val state = remember(client) { ActivityState() }
    val pager = rememberActivityPager<FolderListView, Unit>("folders") { CursorPage(listOf(client.activity.listFolders()), null) }
    val page by pager.state.collectAsState()
    LaunchedEffect(page) {
        state.foldersByLibrary.clear()
        state.foldersByLibrary.addAll(
            page.items
                .firstOrNull()
                ?.libraries
                .orEmpty(),
        )
        state.loading = page.loading
        state.failed = page.failed
    }
    return state
}

/** Only those who configure the server see the details of a run, and can cancel a single one. */
@Composable
internal fun rememberSeesRuns(client: AnyStreamClient): Boolean {
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    return Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
}
