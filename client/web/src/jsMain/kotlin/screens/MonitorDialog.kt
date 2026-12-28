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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.media.count
import anystream.models.MetadataId
import anystream.models.api.UpdateMonitoringBody
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.sentences
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text

/** Says what follows from monitoring several movies before it's done. */
@Composable
internal fun MonitorDialog(
    ids: List<MetadataId>,
    onDone: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val body = remember(ids) { UpdateMonitoringBody(ids, isMonitored = true) }
    val mode = rememberLoaded { client.automation.get().mode }
    val preview = rememberLoaded { client.acquisitions.previewMonitoring(body) }
    var isSaving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun save() {
        if (isSaving) return
        isSaving = true
        error = null
        scope.launch {
            try {
                client.acquisitions.updateMonitoring(body)
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.acquisitionExplanation()
            } finally {
                isSaving = false
            }
        }
    }
    Dialog("Monitor ${count(ids.size, "movie")}?", onClose) {
        LoadingState(preview, "Couldn't check what is missing.")
        preview.value?.sentences(ids.size, mode.value)?.forEach { P { Text(it) } }
        error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (isSaving || (preview.value == null && !preview.hasFailed)) disabled()
                onClick { save() }
            }) { Text("Monitor") }
        }
    }
}
