/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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
package anystream.presentation.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.text
import anystream.models.MediaLinkId
import anystream.models.api.ProblemFileView
import anystream.models.api.ProblemGroupView
import kotlinx.coroutines.launch

/** At most one of them is shown. */
internal class EpisodeFiles(
    val files: EpisodeFilesModel? = null,
    val picker: EpisodePickerModel? = null,
)

/**
 * Lets the user choose the episodes of the files in [group]. A single file is opened at once.
 *
 * @param onDone with the name of the file and of its episodes.
 */
@Composable
internal fun episodeFiles(
    client: AnyStreamClient,
    group: ProblemGroupView,
    onDone: (fileName: String, chosen: String) -> Unit,
    onDismiss: () -> Unit,
): EpisodeFiles {
    val scope = rememberCoroutineScope()
    val folder = group.directoryId
    val single = group.mediaLinkId.takeIf { folder == null }
    // The server doesn't say at once that a file is processed.
    var done by remember { mutableStateOf(emptySet<MediaLinkId>()) }
    var shown by remember { mutableStateOf(single?.let { it to group.name }) }
    val content = remember { ServerContent { folder?.let { client.activity.problemGroupFiles(it) }.orEmpty() } }
    val files = content.value
    val isAlone = single != null || files?.size == 1
    LaunchedEffect(content) { if (folder != null) content.load() }
    LaunchedEffect(files) { files?.singleOrNull()?.let { shown = it.mediaLinkId to it.fileName } }

    val picked = shown
    if (picked != null) {
        val (id, name) = picked
        val picker = key(id.value) {
            produceEpisodePicker(
                client = client,
                fileId = id,
                fileName = name,
                onDone = { chosen ->
                    onDone(name, chosen)
                    done = done + id
                    if (isAlone || files.orEmpty().all { it.mediaLinkId in done }) onDismiss() else shown = null
                },
                onDismiss = { if (isAlone) onDismiss() else shown = null },
            )
        }
        return EpisodeFiles(picker = picker)
    }
    // It is opened in a moment.
    val left = files?.filter { it.mediaLinkId !in done }?.takeUnless { isAlone }
    return EpisodeFiles(
        files = EpisodeFilesModel(
            name = group.name,
            files = left?.map { file ->
                EpisodeFilesModel.EpisodeFile(
                    id = file.mediaLinkId.value,
                    fileName = file.fileName,
                    details = file.details(),
                    isProcessing = file.isProcessing,
                    onChoose = { shown = file.mediaLinkId to file.fileName },
                )
            },
            hasFailed = content.hasFailed,
            onRetry = { scope.launch { content.load() } },
            onDismiss = onDismiss,
        ),
    )
}

/** Like "Match may be wrong · S2 E5 · The Trial". */
fun ProblemFileView.details(): String {
    if (isProcessing) return "Processing…"
    val problems = problems.joinToString { it.text().title }
    val match = episode?.run { listOfNotNull("S$seasonNumber E$number", title?.ifBlank { null }).joinToString(" · ") } ?: title
    return listOfNotNull(problems, match?.let { "Matched with $it" }).joinToString(" · ")
}
