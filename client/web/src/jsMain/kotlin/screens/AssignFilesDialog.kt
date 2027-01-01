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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.models.MetadataId
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionFile
import anystream.models.api.AcquisitionInfo
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.FileAssignments
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.label
import anystream.presentation.server.problemText
import anystream.screens.settings.sections.LoadingState
import anystream.screens.settings.sections.SettingsButton
import anystream.screens.settings.sections.rememberLoaded
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.name
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.RadioInput
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** Asks which episodes the files are, or which file is the movie. */
@Composable
internal fun AssignFilesDialog(
    acquisition: AcquisitionInfo,
    onAssigned: () -> Unit,
    onClose: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded { client.acquisitions.getFiles(acquisition.id) }
    var assignments by remember { mutableStateOf<FileAssignments?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    val response = loaded.value
    LaunchedEffect(response) {
        if (response != null) assignments = FileAssignments(response.files, response.episodes, acquisition.metadataId)
    }

    fun change(changed: FileAssignments) {
        assignments = changed
        error = null
    }

    fun save(files: FileAssignments) {
        if (isSaving || !files.canSave) return
        isSaving = true
        error = null
        scope.launch {
            try {
                client.acquisitions.assignFiles(acquisition.id, files.toList())
                onAssigned()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = e.acquisitionExplanation()
            } finally {
                isSaving = false
            }
        }
    }

    Dialog("Assign files", onClose) {
        LoadingState(loaded, "Couldn't load the files.")
        val shown = assignments
        when {
            shown == null -> {}

            shown.files.isEmpty() -> {
                P { Text("There are no videos that can be assigned. The file list can still be missing.") }
            }

            shown.episodes.isEmpty() -> {
                P { Text("Which file is ${acquisition.title ?: "the movie"}?") }
                MovieFileList(shown, isEnabled = !isSaving) { change(it) }
            }

            else -> {
                P { Text("Choose the episodes of ${acquisition.title ?: "the show"} in each file.") }
                if (shown.canFill) {
                    SettingsButton(
                        if (shown.isStarted) "Assign the rest in order" else "Assign in order",
                        isEnabled = !isSaving,
                    ) { change(shown.fill()) }
                }
                Ul({ classes("list-unstyled", "mt-2", "mb-0") }) {
                    shown.files.forEach { file ->
                        key(file.index) { EpisodeFileRow(file, shown, isEnabled = !isSaving) { change(it) } }
                    }
                }
                val duplicates = shown.duplicates
                if (duplicates.isNotEmpty()) DialogError("More than one file is assigned to ${duplicates.joinToString { it.label }}.")
            }
        }
        error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (isSaving || shown?.canSave != true) disabled()
                onClick { shown?.let(::save) }
            }) { Text("Save") }
        }
    }
}

@Composable
private fun MovieFileList(
    assignments: FileAssignments,
    isEnabled: Boolean,
    onChange: (FileAssignments) -> Unit,
) {
    assignments.files.forEach { file ->
        key(file.index) {
            Label(null, { classes("as-dialog-check") }) {
                RadioInput(checked = assignments.movieFile == file.index) {
                    classes("form-check-input")
                    name("movie-file")
                    if (!isEnabled) disabled()
                    onChange { onChange(assignments.withMovieFile(file.index)) }
                }
                Div({ classes("as-setting-text") }) { FileName(file) }
            }
        }
    }
}

@Composable
private fun EpisodeFileRow(
    file: AcquisitionFile,
    assignments: FileAssignments,
    isEnabled: Boolean,
    onChange: (FileAssignments) -> Unit,
) {
    val ids = assignments.idsOf(file.index)
    Li({ classes("as-assigned-file") }) {
        FileName(file)
        ids.ifEmpty { listOf(null) }.forEachIndexed { index, id ->
            key(index) {
                EpisodeSelect(assignments.episodes, id, file.path, isEnabled) { chosen ->
                    val changed = ids.toMutableList()
                    if (index < changed.size) changed.removeAt(index)
                    if (chosen != null) changed.add(index.coerceAtMost(changed.size), chosen)
                    onChange(assignments.with(file.index, changed))
                }
            }
        }
        assignments.nextEpisodeOf(file.index)?.let { next ->
            Button({
                classes("as-btn-ghost", "mt-2")
                type(ButtonType.Button)
                attr("aria-label", "Add episode ${next.number} to ${file.path}")
                if (!isEnabled) disabled()
                onClick { onChange(assignments.with(file.index, ids + next.metadataId)) }
            }) { Text("Add episode ${next.number}") }
        }
    }
}

/** Two short lists, since shows can have thousands of episodes. */
@Composable
private fun EpisodeSelect(
    episodes: List<AcquisitionEpisode>,
    selected: MetadataId?,
    fileName: String,
    isEnabled: Boolean,
    onSelect: (MetadataId?) -> Unit,
) {
    val seasons = remember(episodes) { episodes.groupBy { it.season } }
    val episode = episodes.find { it.metadataId == selected }
    Div({ classes("as-episode-select") }) {
        DialogSelect(
            label = "Season of $fileName",
            options = listOf<Pair<Int?, String>>(null to if (episode == null) "Choose an episode" else "Leave out") +
                seasons.keys.map { it to if (it == 0) "Specials" else "Season $it" },
            selected = episode?.season,
            isEnabled = isEnabled,
            isLabelShown = false,
        ) { season ->
            // Usually the same number, for example when only the season was wrong.
            val inSeason = seasons[season].orEmpty()
            onSelect((inSeason.find { it.number == episode?.number } ?: inSeason.firstOrNull())?.metadataId)
        }
        if (episode != null) {
            DialogSelect(
                label = "Episode of $fileName",
                options = seasons[episode.season].orEmpty().map {
                    it.metadataId to listOfNotNull("${it.number}", it.title).joinToString(". ")
                },
                selected = episode.metadataId,
                isEnabled = isEnabled,
                isLabelShown = false,
            ) { onSelect(it) }
        }
    }
}

@Composable
private fun FileName(file: AcquisitionFile) {
    Div({ classes("as-download-release", "is-main") }) { Text(file.path.substringAfterLast('/')) }
    val folder = file.path.substringBeforeLast('/', "").ifEmpty { null }
    Div({ classes("as-setting-hint") }) { Text(listOfNotNull(formatBytes(file.sizeBytes), folder).joinToString(" · ")) }
    file.problemText?.let { Div({ classes("as-setting-problem") }) { Text(it) } }
}
