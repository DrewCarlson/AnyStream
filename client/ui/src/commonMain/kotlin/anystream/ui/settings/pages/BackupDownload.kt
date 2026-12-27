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
package anystream.ui.settings.pages

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.presentation.settings.pages.SettingFeedback
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingsModel
import anystream.ui.platform.FileSaving
import anystream.ui.platform.rememberFileSaving
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Stores backups of the server on this device. */
@Stable
internal class BackupDownload(
    private val client: AnyStreamClient,
    private val saving: FileSaving,
    private val scope: CoroutineScope,
) {
    private var running: String? by mutableStateOf(null)
    private var feedback: SettingFeedback? by mutableStateOf(null)

    fun actionsOf(name: String): List<ThingAction> =
        listOf(
            ThingAction("download", "Download", icon = "download", isBusy = running == name, isEnabled = running == null) { start(name) },
        )

    fun withFeedback(things: ThingsModel): ThingsModel = if (things.feedback != null) things else things.copy(feedback = feedback)

    private fun start(name: String) {
        if (running != null) return
        running = name
        scope.launch {
            try {
                if (saving.save(name) { onPart -> client.admin.downloadBackup(name, onPart) }) tell("Backup saved")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                tell("The backup couldn't be saved.")
            } finally {
                running = null
            }
        }
    }

    private fun tell(text: String) {
        feedback = SettingFeedback(text, onShown = { feedback = null })
    }
}

/** Null where there is no place for files. */
@Composable
internal fun rememberBackupDownload(client: AnyStreamClient): BackupDownload? {
    val saving = rememberFileSaving() ?: return null
    val scope = rememberCoroutineScope()
    return remember(client, saving) { BackupDownload(client, saving, scope) }
}
