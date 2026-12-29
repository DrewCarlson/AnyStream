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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.components.CardLink
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.toFinishedTime
import anystream.models.MetadataId
import anystream.models.RecycledFileId
import anystream.models.api.AcquisitionEvent
import anystream.models.api.FileInTheWay
import anystream.models.api.RecycledFileInfo
import anystream.presentation.downloads.formatBytes
import anystream.presentation.server.acquisitionExplanation
import anystream.presentation.server.details
import anystream.presentation.server.fileOrRelease
import anystream.presentation.server.label
import anystream.screens.settings.sections.Loaded
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.SettingsButton
import anystream.util.formatReleaseDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/**
 * What happened to all titles, and the way to the replaced files.
 *
 * @param newest changes when something happened.
 */
@Composable
internal fun DownloadHistory(newest: Int?) {
    val client = LocalAnyStreamClient.current
    var isBinOpen by remember { mutableStateOf(false) }
    var restores by remember { mutableStateOf(0) }
    val recycled = remember(client) { Loaded { client.acquisitions.getRecycled() } }
    LaunchedEffect(newest, restores) { recycled.load() }
    val files = recycled.value.orEmpty()
    if (files.isNotEmpty()) {
        Div({ classes("as-setting-row", "mb-2") }) {
            Div({ classes("as-setting-text") }) {
                Div({ classes("as-setting-label") }) { Text("Recycle bin") }
                Div({ classes("as-setting-hint") }) {
                    val size = formatBytes(files.sumOf { it.sizeBytes })
                    Text("${files.size} replaced ${if (files.size == 1) "file" else "files"} · $size")
                }
            }
            SettingsButton("Show files", "Show files in the recycle bin") { isBinOpen = true }
        }
    }
    BlockedReleases()
    AcquisitionEventList(metadataId = null, newest to restores) { restores++ }
    if (isBinOpen) RecycleBinDialog(files, onRestored = { restores++ }, onClose = { isBinOpen = false })
}

/** What was downloaded for one title. */
@Composable
internal fun DownloadHistoryDialog(
    title: String,
    metadataId: MetadataId,
    onClose: () -> Unit,
) {
    var restores by remember { mutableStateOf(0) }
    Dialog("Downloads for $title", onClose) {
        AcquisitionEventList(metadataId, restores) { restores++ }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}

/** @param changes loads the list again with each new value. */
@Composable
private fun AcquisitionEventList(
    metadataId: MetadataId?,
    changes: Any?,
    onRestored: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val restoring = rememberRestoring(onRestored)
    restoring.question?.let { RestoreDialog(it) }
    val pager = remember(client, metadataId) {
        CursorPager<AcquisitionEvent, String> { cursor ->
            client.acquisitions.getHistory(metadataId, cursor).run { CursorPage(events, nextCursor) }
        }
    }
    var hasLoaded by remember(pager) { mutableStateOf(false) }
    val page by pager.state.collectAsState()
    LaunchedEffect(pager, changes) {
        pager.refresh()
        if (!pager.state.value.failed) hasLoaded = true
    }
    val retry: () -> Unit = {
        scope.launch {
            pager.refresh()
            if (!pager.state.value.failed) hasLoaded = true
        }
    }
    Ul({ classes("list-unstyled") }) {
        page.items.forEach { event ->
            key(event.id) { AcquisitionEventRow(event, isTitleShown = metadataId == null, restoring = restoring) }
        }
    }
    when {
        page.failed && page.items.isEmpty() -> {
            ErrorState("Couldn't load the history", onRetry = retry)
        }

        page.failed -> {
            ErrorBar("Couldn't load the history.", retry)
        }

        !hasLoaded -> {
            LoadingText()
        }

        page.hasMore -> {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                if (page.loading) disabled()
                onClick { scope.launch { pager.loadMore() } }
            }) { Text("Show more") }
        }

        page.items.isEmpty() -> {
            EmptyState("bi-clock-history", "Nothing has been downloaded yet")
        }
    }
}

/**
 * @param isReleaseShown whether the name of the release isn't above all of them.
 * @param restoring for events whose replaced file is still there.
 */
@Composable
internal fun AcquisitionEventRow(
    event: AcquisitionEvent,
    isTitleShown: Boolean = true,
    isReleaseShown: Boolean = true,
    restoring: Restoring? = null,
    action: @Composable () -> Unit = {},
) {
    val id = event.metadataId
    val title = event.title
    val release = event.fileOrRelease?.takeIf { isReleaseShown || it != event.releaseTitle }
    val time = event.happenedAt.toFinishedTime()
    Li({ classes("as-setting-row", "as-download", "is-title") }) {
        if (isTitleShown) DownloadPoster(id, title ?: release.orEmpty())
        Div({ classes("as-setting-text") }) {
            if (isTitleShown) {
                Div({ classes("as-setting-label") }) {
                    when {
                        title == null -> Text(event.releaseTitle ?: event.label)
                        id == null -> Text(title)
                        else -> CardLink("/media/$id", { classes("as-download-title") }) { Text(title) }
                    }
                }
                Div({ classes("as-setting-hint") }) { Text((listOf(event.label) + event.details() + time).joinToString(" · ")) }
            } else {
                Div({ classes("as-setting-label") }) { Text(event.label) }
                Div({ classes("as-setting-hint") }) { Text((event.details() + time).joinToString(" · ")) }
            }
            if (release != null && (title != null || !isTitleShown)) Div({ classes("as-download-release") }) { Text(release) }
        }
        val fileId = event.recycledFileId
        if (fileId != null && restoring != null) {
            Div({ classes("as-download-action") }) {
                SettingsButton(
                    text = "Restore",
                    label = "Restore the replaced file of ${title ?: release.orEmpty()}",
                    isEnabled = restoring.isPossible(fileId),
                ) { restoring.restore(fileId) }
            }
        }
        action()
    }
}

@Composable
private fun RecycleBinDialog(
    files: List<RecycledFileInfo>,
    onRestored: () -> Unit,
    onClose: () -> Unit,
) {
    val restoring = rememberRestoring(onRestored)
    restoring.question?.let { RestoreDialog(it) }
    Dialog("Recycle bin", onClose) {
        P({ classes("as-setting-hint") }) {
            Text(
                if (files.isEmpty()) {
                    "There are no replaced files."
                } else {
                    "Restoring a file puts it back into the library. The file that replaced it goes to the recycle bin, unless " +
                        "it has other episodes too."
                },
            )
        }
        Ul({ classes("list-unstyled") }) {
            files.forEach { file ->
                key(file.id.value) {
                    Li({ classes("as-setting-row", "as-download") }) {
                        Div({ classes("as-setting-text") }) {
                            Div({ classes("as-setting-label") }) { Text(file.title) }
                            Div({ classes("as-download-release") }) { Text(file.fileName) }
                            val details = listOfNotNull(
                                file.quality,
                                formatBytes(file.sizeBytes),
                                "Will be deleted on ${file.deleteAt.formatReleaseDate()}",
                            )
                            Div({ classes("as-setting-hint") }) { Text(details.joinToString(" · ")) }
                        }
                        SettingsButton("Restore", "Restore ${file.fileName}", restoring.isPossible(file.id)) { restoring.restore(file.id) }
                    }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Close") }
        }
    }
}

/** One file after the other, as they can take the same place. */
internal class Restoring(
    private val isBusy: Boolean,
    private val restored: Set<RecycledFileId>,
    /** Others that have to make room for the file, once a person agrees. */
    val question: RestoreQuestion?,
    val restore: (RecycledFileId) -> Unit,
) {
    /** The list can still have one that was restored a moment ago. */
    fun isPossible(id: RecycledFileId): Boolean = !isBusy && id !in restored
}

internal class RestoreQuestion(
    val files: List<FileInTheWay>,
    val onAgree: () -> Unit,
    val onClose: () -> Unit,
)

@Composable
private fun rememberRestoring(onRestored: () -> Unit): Restoring {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var isBusy by remember { mutableStateOf(false) }
    var restored by remember { mutableStateOf(emptySet<RecycledFileId>()) }
    var asked by remember { mutableStateOf<Pair<RecycledFileId, List<FileInTheWay>>?>(null) }

    /** @param agreed the files that the person has seen, null when nobody was asked yet. */
    fun restore(
        id: RecycledFileId,
        agreed: List<FileInTheWay>?,
    ) {
        if (isBusy) return
        isBusy = true
        asked = null
        scope.launch {
            try {
                val present = agreed ?: client.acquisitions.getFilesInTheWay(id)
                if (agreed == null && present.isNotEmpty()) {
                    asked = id to present
                    return@launch
                }
                client.acquisitions.restore(id, present)
                restored += id
                toaster.show("File restored")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                toaster.show("Couldn't restore the file", ToastLevel.Error, e.acquisitionExplanation())
            } finally {
                isBusy = false
            }
            onRestored()
        }
    }
    val question = asked?.let { (id, files) -> RestoreQuestion(files, onAgree = { restore(id, files) }, onClose = { asked = null }) }
    return Restoring(isBusy, restored, question) { restore(it, agreed = null) }
}

/** Names the file that somebody has put there, as it's not the one that replaced the old one. */
@Composable
private fun RestoreDialog(question: RestoreQuestion) {
    Dialog("Replace file?", question.onClose) {
        P({ classes("as-setting-hint") }) {
            Text("This file was added or changed since. It makes room for the restored file and stays in the recycle bin for 7 days.")
        }
        Ul({ classes("as-release-files") }) {
            question.files.forEach { file -> Li { Text("${file.name} · ${formatBytes(file.sizeBytes)}") } }
        }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(question.onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                onClick { question.onAgree() }
            }) { Text("Replace") }
        }
    }
}
