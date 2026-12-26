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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.activeScan
import anystream.client.util.attentionText
import anystream.client.util.filesLabel
import anystream.client.util.hasOwnProblem
import anystream.client.util.statusText
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.rememberActivityPager
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.ProblemCode
import anystream.models.api.ActivityKind
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.FolderView
import anystream.models.api.OperationStateView
import anystream.models.api.ProblemGroupListView
import anystream.util.clockTimeAfter
import app.softwork.routingcompose.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import kotlin.time.Clock

/**
 * What the scan of a library does at the moment.
 *
 * @property progress From 0 to 1, null while the number of files isn't known.
 * @property hasTitles Whether something can be opened already.
 * @property cancelId Of the task that can be cancelled.
 */
internal data class LibraryScan(
    val title: String,
    val details: String?,
    val progress: Float?,
    val hasTitles: Boolean,
    val isDone: Boolean = false,
    val cancelId: String? = null,
)

internal val List<FolderView>.neverScanned: Boolean
    get() = isNotEmpty() && all { it.lastScanCompletedAt == null }

/** Null while the library isn't scanned. Older servers don't send a [snapshot], but the progress of each folder. */
internal fun libraryScan(
    libraryId: LibraryId,
    folders: List<FolderView>,
    snapshot: ActivitySnapshot?,
): LibraryScan? {
    val isNew = folders.isEmpty() || folders.neverScanned
    val filesTitle = if (isNew) "Adding files" else "Checking files"
    val hasTitles = folders.any { it.readyCount > 0 }
    val task = snapshot?.tasks?.firstOrNull { it.kind == ActivityKind.SCAN && it.libraryId == libraryId }
    if (task != null) {
        val isDone = task.state == ActivityState.DONE
        // The result follows as soon as the folders are loaded again.
        if (isDone && !isNew) return null
        val title = when {
            task.state == ActivityState.WAITING -> "Waiting"
            task.total == null && !isDone -> FINDING_FILES
            else -> filesTitle
        }
        return LibraryScan(
            title = title,
            details = task.details()?.takeIf { it != title },
            progress = if (isDone) 1f else task.progress,
            hasTitles = hasTitles || (task.total != null && task.done > 0),
            isDone = isDone,
            cancelId = task.id.takeIf { task.canCancel && !isDone },
        )
    }

    // The server only tells about a scan after a moment.
    if (snapshot != null && !isNew) return null
    val scans = folders.mapNotNull { it.activeScan }.ifEmpty { return null }
    if (scans.any { !it.discoveryComplete }) return LibraryScan(FINDING_FILES, null, null, hasTitles)
    val done = scans.sumOf { it.filesProcessed }
    val total = scans.sumOf { it.filesTotal }
    return LibraryScan(
        title = filesTitle,
        details = if (total > 0) "${formatCount(done)} of ${fileCount(total)}" else null,
        progress = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else null,
        hasTitles = hasTitles,
    )
}

private fun ActivityTask.details(): String? =
    statusText { clockTimeAfter(it - Clock.System.now()) }?.removePrefix(FINDING_FILES)?.removePrefix(" · ")?.ifEmpty { null }

/** Below the name of a library: its scan, what was added by the first one, and what has to be done. */
@Composable
internal fun LibraryStatus(
    library: Library,
    folders: List<FolderView>,
    snapshot: ActivitySnapshot?,
) {
    val router = Router.current
    val scan = libraryScan(library.id, folders, snapshot)
    val isScanning = scan != null && !scan.isDone
    var wasAdded by remember(library.id) { mutableStateOf(false) }
    LaunchedEffect(folders.isEmpty(), folders.neverScanned) { if (folders.isEmpty() || folders.neverScanned) wasAdded = true }
    LaunchedEffect(isScanning) { if (isScanning && folders.isNotEmpty() && !folders.neverScanned) wasAdded = false }

    val ready = folders.sumOf { it.readyCount }
    val problems = folders.sumOf { it.unmatchedCount + it.brokenCount }
    val openLibrary = { router.navigate("/library/${library.id}") }
    val review = { router.navigate("/settings/library/items?libraryId=${library.id}") }

    if (scan != null) {
        ScanProgress(scan, openLibrary.takeIf { scan.hasTitles && (folders.isEmpty() || folders.neverScanned) })
        if (problems > 0 && !folders.neverScanned) AttentionRow(attentionText(problems), null, review)
        return
    }
    if (folders.isEmpty()) return
    if (wasAdded && ready > 0 && folders.none { it.lastScanCompletedAt == null }) {
        val hasPreviews = snapshot?.tasks.orEmpty().any { it.kind == ActivityKind.PREVIEWS && it.state != ActivityState.DONE }
        val details = listOfNotNull(
            "${attentionText(problems)}.".takeIf { problems > 0 },
            "Thumbnails follow in the background.".takeIf { hasPreviews },
        )
        Div({
            classes("as-library-status")
            attr("role", "status")
        }) {
            Div({ classes("as-library-status-title") }) { Text("${fileCount(ready)} added") }
            if (details.isNotEmpty()) Div({ classes("as-library-status-details") }) { Text(details.joinToString(" ")) }
            Div({ classes("as-library-status-actions") }) {
                PrimaryButton("Open library") { openLibrary() }
                if (problems > 0) SecondaryButton("Review ${fileCount(problems)}") { review() }
            }
        }
        return
    }
    if (problems > 0) AttentionRow(attentionText(problems), problemFolders(library.id), review)
    folders.hint(problems)?.let { hint ->
        Div({ classes("as-library-status") }) { Div({ classes("as-library-status-details") }) { Text(hint) } }
    }
}

@Composable
internal fun ScanProgress(
    scan: LibraryScan,
    onOpen: (() -> Unit)? = null,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var isCancelling by remember { mutableStateOf(false) }

    Div({ classes("as-library-status") }) {
        // The numbers change every second, so only the title is read out.
        Div({
            classes("as-library-status-title")
            attr("role", "status")
        }) { Text(scan.title) }
        scan.details?.let { Div({ classes("as-library-status-details") }) { Text(it) } }
        Div({
            classes("as-library-scan-bar")
            if (scan.progress == null) classes("indeterminate")
            attr("role", "progressbar")
            attr("aria-label", scan.title)
            scan.progress?.let {
                attr("aria-valuemin", "0")
                attr("aria-valuemax", "100")
                attr("aria-valuenow", "${(it * 100).toInt()}")
            }
        }) { Div({ scan.progress?.let { attr("style", "transform: scaleX($it)") } }) }
        if (onOpen == null && scan.cancelId == null) return@Div
        Div({ classes("as-library-status-actions") }) {
            if (onOpen != null) PrimaryButton("Open library") { onOpen() }
            scan.cancelId?.let { id ->
                SecondaryButton("Cancel", enabled = !isCancelling) {
                    isCancelling = true
                    scope.launch {
                        try {
                            client.activity.cancelTask(id)
                            toaster.show("Canceling…", ToastLevel.Info)
                            client.activityStore.invalidate()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            toaster.show("Couldn't cancel", ToastLevel.Error, "Try again.")
                        } finally {
                            isCancelling = false
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttentionRow(
    title: String,
    details: String?,
    onReview: () -> Unit,
) {
    Div({ classes("as-library-status", "as-library-attention") }) {
        BiIcon("bi-exclamation-circle")
        Div({ classes("as-library-attention-text") }) {
            Div({ classes("as-library-status-title") }) { Text(title) }
            if (details != null) Div({ classes("as-library-status-details") }) { Text(details) }
        }
        SecondaryButton("Review") { onReview() }
    }
}

/** Like "24 in Varnholm, 7 in Tidewrack", null until it is loaded. */
@Composable
private fun problemFolders(libraryId: LibraryId): String? {
    val client = LocalAnyStreamClient.current
    val pager = rememberActivityPager<ProblemGroupListView, Unit>("library-problems", libraryId, libraryId = libraryId) {
        CursorPage(listOf(client.activity.problemGroups(libraryId = libraryId, limit = 2)), null)
    }
    val page by pager.state.collectAsState()
    val list = page.items.firstOrNull() ?: return null
    if (list.groups.isEmpty()) return null
    val names = list.groups.map { if (it.directoryId == null) it.name else "${formatCount(it.files)} in ${it.name}" }
    val more = list.total - names.size
    return names.joinToString(", ") + if (more > 0) ", and $more more" else ""
}

/** What else keeps the library from being complete, null when nothing does. */
private fun List<FolderView>.hint(problems: Int): String? {
    val total = sumOf { it.itemsCount }
    val pending = (total - sumOf { it.readyCount } - problems).coerceAtLeast(0)
    val waiting = minOf(pending, sumOf { it.problemCounts[ProblemCode.WAITING_FOR_DETAILS] ?: 0 })
    val failed = count { it.latestScan?.hasOwnProblem == true }
    return when {
        failed > 0 -> if (failed == 1) "1 folder needs a new scan" else "$failed folders need a new scan"
        any { it.latestScan?.state == OperationStateView.Cancelled } -> "Scan canceled · Some files may be missing"
        any { it.lastScanCompletedAt == null } -> "Waiting for a scan"
        waiting > 0 -> ProblemCode.WAITING_FOR_DETAILS.filesLabel(waiting)
        pending > 0 -> if (pending == 1) "1 file isn't ready" else "${formatCount(pending)} files aren't ready"
        total == 0 -> "No media files found"
        else -> null
    }
}

private const val FINDING_FILES = "Finding files"

internal fun fileCount(count: Int): String = if (count == 1) "1 file" else "${formatCount(count)} files"

/** With commas, like "1,284". */
internal fun formatCount(count: Int): String =
    count
        .toString()
        .reversed()
        .chunked(3)
        .joinToString(",")
        .reversed()
