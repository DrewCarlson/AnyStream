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
import anystream.components.activity.changesActivity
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
    val activeFolderCount: Int get() = foldersByLibrary.sumOf { lib -> lib.folders.count { it.activeOperation != null } }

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
    LaunchedEffect(client, state) {
        client.notifications.notifications.onSubscription { state.refresh(client) }.filter { it.changesActivity() }.conflate().collect {
            state.refresh(client)
            delay(500)
        }
    }
    return state
}
