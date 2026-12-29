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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.detail
import anystream.client.util.title
import anystream.client.util.withFailedFiles
import anystream.components.ErrorBar
import anystream.components.LinkedText
import anystream.components.LocalToaster
import anystream.components.activity.ActivityItemList
import anystream.components.activity.BiIcon
import anystream.components.activity.rememberActivityRequests
import anystream.components.activity.toFinishedTime
import anystream.components.media.count
import anystream.models.api.ActivityHistoryEntry
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.presentation.server.activityItems
import anystream.screens.settings.fileAddress
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import kotlin.time.Instant

private const val ENTRIES_SHOWN = 5
private const val MORE_ENTRIES = 20
private const val FILES_SHOWN = 100

/** Finished work. It is loaded again when [changedAt] is another time. */
@Composable
internal fun RecentActivity(changedAt: Instant?) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val pager = remember(client) {
        CursorPager<ActivityHistoryEntry, Long> { before ->
            client.activity.history(before).let { CursorPage(it.entries, it.nextBefore) }
        }
    }
    val page by pager.state.collectAsState()
    var shown by remember { mutableIntStateOf(ENTRIES_SHOWN) }
    LaunchedEffect(pager, changedAt) { pager.refresh() }

    if (page.failed) {
        ErrorBar("Couldn't load what was done recently.") { scope.launch { pager.refresh() } }
    }
    val entries = page.items
    if (entries.isEmpty()) return
    val withFailedFiles = entries.withFailedFiles()
    ActivityGroup("Recent", trailing = {
        if (entries.size > shown || page.hasMore) {
            Button({
                classes("as-activity-more")
                type(ButtonType.Button)
                onClick {
                    shown += MORE_ENTRIES
                    if (entries.size < shown && page.hasMore) scope.launch { pager.loadMore() }
                }
            }) { Text("Show more") }
        }
    }) {
        Ul({ classes("list-unstyled", "as-activity-list") }) {
            entries.take(shown).forEach { entry ->
                key(entry.id) { RecentRow(entry, entry.kind.takeIf { entry.id in withFailedFiles }) }
            }
        }
    }
}

/** @param failedKind Set when the files that failed can be shown. */
@Composable
private fun RecentRow(
    entry: ActivityHistoryEntry,
    failedKind: ActivityKind?,
) {
    var isOpen by remember { mutableStateOf(false) }
    val hasDetails = entry.itemCount > 0
    var showsDetails by remember { mutableStateOf(false) }
    val hasProblem = entry.failed > 0 || entry.result == ActivityResult.FAILED
    Li {
        Div({ classes("as-activity-item") }) {
            when {
                hasProblem -> BiIcon("bi-exclamation-circle", listOf("as-text-warning"))
                entry.result == ActivityResult.CANCELLED -> BiIcon("bi-x-circle")
                else -> BiIcon("bi-check2-circle")
            }
            Div({ classes("as-activity-item-text") }) {
                Div { Text(entry.title) }
                entry.detail()?.let { Div({ classes("as-activity-item-detail") }) { Text(it) } }
            }
            if (hasDetails) {
                Button({
                    classes("as-btn-ghost", "flex-shrink-0")
                    type(ButtonType.Button)
                    attr("aria-label", "Details: ${entry.title}")
                    attr("aria-expanded", showsDetails.toString())
                    onClick { showsDetails = !showsDetails }
                }) { Text("Details") }
            }
            if (failedKind != null) {
                Button({
                    classes("as-btn-secondary", "flex-shrink-0")
                    type(ButtonType.Button)
                    attr("aria-label", "${if (isOpen) "Hide" else "Show"} files: ${entry.title}")
                    attr("aria-expanded", isOpen.toString())
                    onClick { isOpen = !isOpen }
                }) { Text(if (isOpen) "Hide files" else "Show files") }
            }
            Span({ classes("as-activity-item-detail", "text-nowrap") }) { Text(entry.finishedAt.toFinishedTime()) }
        }
        if (showsDetails) ActivityItemList(activityItems(LocalAnyStreamClient.current, entry))
        if (isOpen && failedKind != null) FailedFiles(failedKind) { isOpen = false }
    }
}

@Composable
private fun FailedFiles(
    kind: ActivityKind,
    onRetried: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val requests = rememberActivityRequests()
    val files = rememberLoaded { client.activity.failures(kind) }
    Div({ classes("as-activity-failures") }) {
        LoadingState(files, "Couldn't load the files.")
        val list = files.value ?: return@Div
        if (list.isEmpty()) {
            P({ classes("as-activity-item-detail") }) { Text("None of these files have a problem anymore.") }
            return@Div
        }
        Ul({ classes("list-unstyled") }) {
            list.take(FILES_SHOWN).forEach { file ->
                key(file.mediaLinkId) {
                    Li {
                        LinkedText(fileAddress(file.mediaLinkId.value)) { Text(file.fileName) }
                        val detail = listOfNotNull(file.libraryName, file.message).joinToString(" · ")
                        if (detail.isNotEmpty()) Div({ classes("as-activity-item-detail") }) { Text(detail) }
                    }
                }
            }
            if (list.size > FILES_SHOWN) {
                Li({ classes("as-activity-item-detail") }) { Text("And ${count(list.size - FILES_SHOWN, "more file")}") }
            }
        }
        SettingsButton("Try again", isEnabled = !requests.isBusy) {
            requests.run("Couldn't try again") {
                client.activity.retryFailures(kind)
                toaster.show("Trying ${count(list.size, "file")} again")
                onRetried()
            }
        }
    }
}
