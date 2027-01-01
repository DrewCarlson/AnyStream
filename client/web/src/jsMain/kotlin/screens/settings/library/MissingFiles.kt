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
package anystream.screens.settings.library

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.DialogFrame
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.settings.FooterButton
import anystream.components.settings.FormPart
import anystream.components.settings.SubmitButton
import anystream.models.Library
import anystream.models.api.MissingFile
import anystream.models.api.MissingFilesResponse
import anystream.util.relativeTimeAgo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*

/** Shows how many files of the [library] are gone from the disk, loaded again with each [refreshKey]. */
@Composable
fun MissingFiles(
    library: Library,
    refreshKey: Any?,
    onRemoved: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var missing by remember(library.id) { mutableStateOf<MissingFilesResponse?>(null) }
    var isOpen by remember(library.id) { mutableStateOf(false) }
    var isRemoving by remember(library.id) { mutableStateOf(false) }

    LaunchedEffect(library.id, refreshKey) {
        try {
            missing = client.library.getMissingFiles(library.id)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Keeps what was loaded before.
        }
    }

    val current = missing?.takeIf { it.total > 0 } ?: return
    Div({ classes("as-library-missing") }) {
        Button({
            classes("as-btn-secondary")
            onClick { isOpen = true }
        }) { Text(missingFilesLabel(current.total)) }
    }
    if (!isOpen) return

    fun remove() {
        if (isRemoving) return
        isRemoving = true
        scope.launch {
            try {
                val result = client.library.removeMissingFiles(library.id)
                toaster.show(
                    "Removed ${filesLabel(result.removed)}",
                    if (result.kept > 0) ToastLevel.Warning else ToastLevel.Success,
                    "Kept ${filesLabel(result.kept)} because they're back or their folder can't be read."
                        .takeIf { result.kept > 0 },
                )
                isOpen = false
                // Those of before are gone, also when the rest can't be loaded.
                missing = null
                try {
                    missing = client.library.getMissingFiles(library.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // They are loaded again with the next scan.
                }
                onRemoved()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toaster.show("Couldn't remove the missing files", ToastLevel.Error, "Try again later.")
            } finally {
                isRemoving = false
            }
        }
    }

    val title = missingFilesLabel(current.total)
    DialogFrame(title, onClose = { isOpen = false }, attrs = { classes("as-form-dialog") }) {
        FormPart(
            title = title,
            help = library.name,
            isBusy = isRemoving,
            onSubmit = ::remove,
            footer = {
                FooterButton("Close") { isOpen = false }
                SubmitButton(if (isRemoving) "Removing…" else "Remove from library", isEnabled = !isRemoving)
            },
        ) { MissingFileList(current) }
    }
}

@Composable
private fun MissingFileList(missing: MissingFilesResponse) {
    P {
        Text(
            "These files are no longer on disk, so they're hidden from the library. " +
                "If a scan finds them again, they come back with their playback positions. ",
        )
        Text("If their disk is disconnected, reconnect it and scan the library instead of removing them.")
    }
    P {
        if (missing.keptDays > 0) Text("Missing files are removed automatically after ${missing.keptDays} days. ")
        Text("Removing them deletes their playback positions but keeps the watch history.")
    }
    Ul({ classes("as-missing-files") }) {
        missing.files.forEach { file ->
            key(file.id.value) { MissingFileItem(file) }
        }
    }
    if (missing.total > missing.files.size) P { Text("And ${missing.total - missing.files.size} more.") }
}

@Composable
private fun MissingFileItem(file: MissingFile) {
    Li {
        Div { Text(file.title ?: file.path.substringAfterLast('/').substringAfterLast('\\')) }
        Div({ classes("as-folder-status-path") }) { Text(file.path) }
        Div({ classes("as-folder-status-path") }) { Text("Went missing ${relativeTimeAgo(file.missingSince)}") }
    }
}

private fun filesLabel(count: Int): String = if (count == 1) "1 file" else "$count files"

private fun missingFilesLabel(count: Int): String = if (count == 1) "1 missing file" else "$count missing files"
