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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.api.AnyStreamApiCore
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.api.BackupReason
import anystream.models.api.BackupsResponse
import anystream.models.api.DatabaseBackup
import anystream.models.api.SettingView
import io.ktor.http.HttpStatusCode
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLAnchorElement
import org.w3c.dom.url.URL
import org.w3c.fetch.Headers
import org.w3c.fetch.RequestInit
import org.w3c.files.Blob

private const val INTERVAL = "backups.interval"
private const val KEPT = "backups.kept"

private class BackupState(
    val response: BackupsResponse,
    val settings: Map<String, SettingView>,
)

@Composable
internal fun BackupList() {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val state = rememberLoaded {
        BackupState(client.admin.getBackups(), listOf(INTERVAL, KEPT).associateWith { client.settings.get(it) })
    }
    var current by remember { mutableStateOf<String?>(null) }

    /** Only one at a time, as they wait for each other on the server. */
    fun change(
        progress: String,
        done: String?,
        failure: String,
        request: suspend () -> Unit,
    ) {
        if (current != null) return
        current = progress
        scope.launch {
            try {
                request()
                if (done != null) toaster.show(done, ToastLevel.Success)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val isExplained = (e as? AnyStreamClientException)?.response?.status == HttpStatusCode.UnprocessableEntity
                toaster.show(failure, ToastLevel.Error, e.message.takeIf { isExplained })
            } finally {
                current = null
            }
            state.load()
        }
    }

    P {
        Text(
            "Backups contain users, settings, titles and what was watched, but not your files and pictures. Copy them to another computer to be safe when a disk breaks. They contain the passwords of all users in a protected form, so keep them private.",
        )
    }
    LoadingState(state, "The backups could not be loaded.")
    val loaded = state.value ?: return
    val response = loaded.response
    RestoreState(response, isEnabled = current == null) {
        change("Cancelling…", "The database stays as it is", "The restore could not be cancelled") { client.admin.cancelRestore() }
    }
    BackupSettings(loaded.settings, isEnabled = current == null) { key, value ->
        change("Saving…", null, "The setting could not be saved") { client.settings.update(key, value) }
    }
    Div({
        classes("d-flex", "flex-wrap", "align-items-center", "mt-3")
        style { gap(12.px) }
    }) {
        SettingsButton("Back up now", isEnabled = current == null) {
            change("Creating the backup…", "The backup was created", "The backup could not be created") { client.admin.createBackup() }
        }
        // Always there, as screen readers only announce changes of its text.
        Span({ attr("role", "status") }) { Text(current.orEmpty()) }
    }
    if (response.backups.isEmpty()) P({ classes("mt-3") }) { Text("There is no backup yet.") }
    Ul({
        classes("list-unstyled", "mb-3")
        attr("aria-label", "Backups")
    }) {
        response.backups.forEach { backup ->
            key(backup.name) {
                BackupRow(
                    backup = backup,
                    isEnabled = current == null,
                    onDownload = {
                        change("Downloading…", null, "The backup could not be downloaded") { download(client, backup.name) }
                    },
                    onRestore = {
                        change("Checking the backup…", null, "The backup can't be restored") { client.admin.prepareRestore(backup.name) }
                    },
                    onDelete = {
                        change("Deleting…", "The backup was deleted", "The backup could not be deleted") {
                            client.admin.deleteBackup(backup.name)
                        }
                    },
                )
            }
        }
    }
    P({
        classes("text-secondary", "small")
        style { property("overflow-wrap", "anywhere") }
    }) { Text("Stored in ${response.folder}") }
}

@Composable
private fun RestoreState(
    response: BackupsResponse,
    isEnabled: Boolean,
    onCancel: () -> Unit,
) {
    val prepared = response.preparedRestore
    if (prepared != null) {
        Div({
            classes("border", "border-warning", "rounded-3", "p-3", "mb-3")
            attr("role", "alert")
        }) {
            P {
                Text(
                    "Restart the server to restore $prepared. Until then nothing changes. What happens until the restart will be lost, and everybody has to sign in again. The current database is saved before.",
                )
            }
            SettingsButton("Cancel the restore", isEnabled = isEnabled, onClick = onCancel)
        }
        return
    }
    val result = response.lastRestore ?: return
    val problem = result.problem
    if (problem == null) {
        FormMessage("The database was restored when the server started.", isError = false)
    } else {
        FormMessage("The database was not restored, the server uses the one from before. $problem", isError = true)
    }
}

@Composable
private fun BackupSettings(
    settings: Map<String, SettingView>,
    isEnabled: Boolean,
    onChange: (key: String, value: String) -> Unit,
) {
    settings[INTERVAL]?.let { setting ->
        SelectRow(
            label = "Automatic backups",
            description = "Created while the server runs",
            options = withCurrent(
                listOf("0" to "Off", "12h" to "Every 12 hours", "24h" to "Every day", "72h" to "Every 3 days", "168h" to "Every week"),
                setting.value,
            ),
            selected = setting.value.trim('"'),
            isEnabled = isEnabled,
        ) { onChange(INTERVAL, "\"$it\"") }
    }
    settings[KEPT]?.let { setting ->
        SelectRow(
            label = "Automatic backups to keep",
            description = "The oldest ones are deleted, but never those you create yourself",
            options = withCurrent(listOf("3", "7", "14", "30").map { it to it }, setting.value),
            selected = setting.value.trim('"'),
            isEnabled = isEnabled,
        ) { onChange(KEPT, it) }
    }
}

/** Other values can be set with the API. */
internal fun withCurrent(
    options: List<Pair<String, String>>,
    current: String,
): List<Pair<String, String>> {
    val value = current.trim('"')
    return if (options.any { it.first == value }) options else options + (value to value)
}

@Composable
private fun BackupRow(
    backup: DatabaseBackup,
    isEnabled: Boolean,
    onDownload: () -> Unit,
    onRestore: () -> Unit,
    onDelete: () -> Unit,
) {
    val time = backup.createdAt.toLocalText()
    val reason = when (backup.reason) {
        BackupReason.MANUAL -> "Created by you or another administrator"
        BackupReason.SCHEDULED -> "Automatic"
        BackupReason.BEFORE_UPDATE -> "Before an update of the server"
        BackupReason.BEFORE_RESTORE -> "Before another backup was restored"
        null -> backup.name
    }
    SettingsRow(time, listOf("$reason · ${formatBytes(backup.sizeBytes)}")) {
        SettingsButton("Download", "Download the backup of $time", isEnabled, onClick = onDownload)
        SettingsButton("Restore", "Restore the backup of $time", isEnabled) {
            val question = "Restore the backup of $time? It replaces the database when you restart the server. " +
                "Everything since then is lost, and everybody has to sign in again."
            if (window.confirm(question)) onRestore()
        }
        SettingsButton("Delete", "Delete the backup of $time", isEnabled, isDangerous = true) {
            if (window.confirm("Delete the backup of $time? This can't be undone.")) onDelete()
        }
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

internal fun saveFile(
    content: Blob,
    name: String,
) {
    val url = URL.createObjectURL(content)
    val link = document.createElement("a") as HTMLAnchorElement
    link.href = url
    link.download = name
    link.click()
    // Some browsers read it later.
    window.setTimeout({ URL.revokeObjectURL(url) }, 60_000)
}
