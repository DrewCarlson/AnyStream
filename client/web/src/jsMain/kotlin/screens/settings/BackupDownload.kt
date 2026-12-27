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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.api.AnyStreamApiCore
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.presentation.settings.things.ThingAction
import anystream.util.saveFile
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import org.w3c.fetch.Headers
import org.w3c.fetch.RequestInit

/** What the browser can do with a backup, by its name. */
@Composable
internal fun rememberBackupDownload(): (name: String) -> List<ThingAction> {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf<String?>(null) }
    return { name ->
        val action = ThingAction("download", "Download", icon = "download", isBusy = running == name, isEnabled = running == null) {
            running = name
            scope.launch {
                try {
                    download(client, name)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    toaster.show("Couldn't download the backup. Try again.", ToastLevel.Error)
                } finally {
                    running = null
                }
            }
        }
        listOf(action)
    }
}

/** A link couldn't send the session, which must not be part of an address. */
private suspend fun download(
    client: AnyStreamClient,
    name: String,
) {
    val headers = Headers().apply { append(AnyStreamApiCore.SESSION_KEY, client.user.token.orEmpty()) }
    val response = window
        .fetch(client.core.serverUrl.orEmpty() + client.admin.backupPath(name), RequestInit(headers = headers))
        .await()
    check(response.ok) { "The server answered with ${response.status}" }
    saveFile(response.blob().await(), name)
}
