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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.util.CommandAction
import anystream.client.util.CursorPage
import anystream.client.util.ProblemFix
import anystream.client.util.describe
import anystream.client.util.matches
import anystream.client.util.text
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.activity.ItemStatePill
import anystream.components.activity.PageControls
import anystream.components.activity.ProblemCard
import anystream.components.activity.ProblemGroups
import anystream.components.activity.rememberActivityPager
import anystream.components.media.DOWNLOAD_FILE
import anystream.components.media.count
import anystream.components.media.rememberFileDownload
import anystream.components.submit
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.ProblemCode
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemSummaryView
import anystream.models.api.ItemVerbState
import anystream.models.api.fileName
import anystream.models.api.isDisc
import anystream.routing.OverviewPage
import anystream.screens.settings.fileAddress
import anystream.screens.settings.filesAddress
import anystream.util.relativeTimeAgo
import anystream.util.relativeTimeUntil
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

private data class VerbCategory(
    val key: String,
    val label: String,
    val tone: String,
    val descr: String,
)

private val VERB_CATEGORIES = listOf(
    VerbCategory("attention", "Needs attention", "broken", "Choose a match for unidentified files, or review processing errors and retry."),
    VerbCategory("all", "All files", "all", "All files in your libraries"),
    VerbCategory("broken", "Broken", "broken", "Files with processing errors. Check the details, fix the cause, then retry."),
    VerbCategory("unmatched", "Unmatched", "unmatched", "Files without a matching title. Choose a movie or show to continue."),
    VerbCategory("inflight", "Processing", "inflight", "Files currently being processed"),
    VerbCategory("waiting", "Waiting", "inflight", "Files whose details aren't available yet. They're added automatically."),
    VerbCategory("ok", "Ready", "ok", "Files ready to watch"),
)

@Composable
fun ItemsTab() {
    val link = remember { Url(window.location.href).parameters }
    var folder by remember { mutableStateOf(link["directoryId"]?.let(::DirectoryId)) }
    var libraryId by remember { mutableStateOf(link["libraryId"]?.let(::LibraryId)) }
    val libraries by LocalAnyStreamClient.current.library.libraries
        .collectAsState()
    var problem by remember { mutableStateOf(link["problem"]?.let { code -> ProblemCode.entries.firstOrNull { it.name == code } }) }
    var filter by remember { mutableStateOf("attention") }
    var isGrouped by remember { mutableStateOf(link["view"] != "files") }

    val category = when (filter) {
        "attention" -> ItemVerbState.ATTENTION
        "broken" -> ItemVerbState.BROKEN
        "unmatched" -> ItemVerbState.UNMATCHED
        "inflight" -> ItemVerbState.IN_FLIGHT
        "waiting" -> ItemVerbState.WAITING
        "ok" -> ItemVerbState.HEALTHY
        else -> null
    }
    val active = VERB_CATEGORIES.first { it.key == filter }

    P({ classes("as-items-verb-descr") }) { Text(problem?.text()?.explanation ?: active.descr) }
    libraries.firstOrNull { it.id == libraryId }?.let { library ->
        Div({ classes("as-activity-toolbar") }) {
            Span { Text("Only files in ${library.name}") }
            Button({
                classes("as-btn-ghost")
                onClick { libraryId = null }
            }) { Text("Show all libraries") }
        }
    }
    if (folder != null) {
        Div({ classes("as-activity-toolbar") }) {
            Span { Text("Only files in one folder") }
            Button({
                classes("as-btn-ghost")
                onClick { folder = null }
            }) { Text("Show all folders") }
        }
    }
    if (filter == "attention") {
        ProblemGroups(libraryId, folder, selected = problem, onSelect = { problem = it })
    }
    Div({ classes("as-activity-toolbar") }) {
        Div({ classes("as-items-verb-chips") }) {
            VERB_CATEGORIES.forEach { c ->
                Button({
                    classes("as-items-verb-chip", "tone-${c.tone}")
                    if (filter == c.key && problem == null) classes("active")
                    attr("aria-pressed", (filter == c.key && problem == null).toString())
                    onClick {
                        filter = c.key
                        problem = null
                    }
                }) {
                    Text(c.label)
                }
            }
        }
        Div({ classes("as-activity-toolbar-spacer") })
        if (filter == "attention") {
            GroupingButton(isGrouped) { isGrouped = it }
        }
    }
    if (filter == "attention" && isGrouped) {
        ProblemFolders(folder, problem, libraryId = libraryId)
    } else {
        FileList(category, problem, folder, libraryId = libraryId)
    }
}

@Composable
internal fun GroupingButton(
    isGrouped: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Button({
        classes("as-btn-ghost")
        onClick { onChange(!isGrouped) }
    }) { Text(if (isGrouped) "Show single files" else "Group by folder") }
}

private val FOLDER_PAGE = Regex("(?:folders|problems)/[^/]+")

/** @param from The page of a folder below the one of the files, like `problems/id`, which the file leads back to. */
internal fun fileAddress(
    id: MediaLinkId,
    from: String? = null,
): String = fileAddress(id.value) + from?.let { "?from=$it" }.orEmpty()

/** The page that was given to [fileAddress]. */
internal fun folderPageOf(address: String): String? = Url(address).parameters["from"]?.takeIf(FOLDER_PAGE::matches)

/**
 * @param folderPath of [folder], so that the list isn't loaded again when files change elsewhere.
 * @param from See [fileAddress].
 */
@Composable
internal fun FileList(
    category: ItemVerbState?,
    problem: ProblemCode?,
    folder: DirectoryId?,
    from: String? = null,
    folderPath: String? = null,
    libraryId: LibraryId? = null,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val pager = rememberActivityPager<ItemSummaryView, Pair<Long, MediaLinkId>>(
        "items",
        category,
        problem,
        folder,
        libraryId,
        libraryId = libraryId,
        itemFilter = { (libraryId == null || it.libraryId == libraryId) && it.matches(category, problem, folderPath) },
    ) { cursor ->
        val page = client.activity.listItems(
            libraryId = libraryId,
            verbState = category.takeIf { problem == null },
            problem = problem,
            directoryId = folder,
            limit = 25,
            beforeUpdatedAt = cursor?.first,
            beforeMediaLinkId = cursor?.second,
        )
        CursorPage(page.items, page.nextBefore?.let { it to checkNotNull(page.nextBeforeId) })
    }
    val page by pager.state.collectAsState()
    if (page.loading && page.items.isEmpty()) ItemLoading()
    if (page.items.isNotEmpty() || (!page.loading && !page.failed)) {
        ItemTable(
            items = page.items,
            isAttention = category == ItemVerbState.ATTENTION,
        ) { router.navigate(fileAddress(it, from)) }
        Div({ classes("as-activity-toolbar-count") }) { Text("${count(page.items.size, "file")} loaded") }
    }
    PageControls(pager, page, showLoading = page.items.isNotEmpty())
}

@Composable
private fun ItemTable(
    items: List<ItemSummaryView>,
    isAttention: Boolean,
    onOpen: (MediaLinkId) -> Unit,
) {
    val onDownload = rememberFileDownload()
    Div({ classes("as-item-table") }) {
        if (items.isEmpty()) {
            Div({ classes("as-attention-empty") }) {
                anystream.components.activity.BiIcon("bi-check2-circle")
                H3 { Text(if (isAttention) "No files need attention" else "No files to show") }
                if (!isAttention) P { Text("Files appear here after a library scan.") }
            }
            return@Div
        }
        items.forEachIndexed { i, item ->
            Div({
                classes("as-item-row")
                if (i < items.size - 1) classes("with-divider")
                attr("role", "link")
                attr("tabindex", "0")
                onKeyDown {
                    // Not for the button in the row.
                    if (it.key == "Enter" && it.target == it.currentTarget) onOpen(item.mediaLinkId)
                }
                classes("clickable")
                onClick { onOpen(item.mediaLinkId) }
            }) {
                Div {
                    Div({
                        classes("as-item-title")
                        if (item.metadataTitle == null) classes("as-item-title-unknown")
                    }) {
                        Text(item.metadataTitle ?: item.fileName)
                    }
                    if (item.metadataTitle != null) {
                        Div({ classes("as-item-path") }) { Text(item.fileName) }
                    }
                    Div({ classes("as-item-hint") }) {
                        Text(
                            when (item.verbState) {
                                ItemVerbState.UNMATCHED -> {
                                    "Choose a matching title"
                                }

                                ItemVerbState.BROKEN -> {
                                    item.problems
                                        .firstOrNull()
                                        ?.code
                                        ?.text()
                                        ?.title
                                        ?: "Review the error and retry processing"
                                }

                                ItemVerbState.IN_FLIGHT -> {
                                    "Processing this file…"
                                }

                                ItemVerbState.WAITING -> {
                                    val next = item.problems.firstNotNullOfOrNull { it.retryAt }
                                    if (next == null) "Waiting for details" else "Next attempt ${relativeTimeUntil(next)}"
                                }

                                else -> {
                                    "Ready to watch"
                                }
                            },
                        )
                    }
                }
                Div { ItemStatePill(item.verbState) }
                Div({ classes("as-item-library") }) { Text(item.libraryName.orEmpty()) }
                Div({ classes("as-item-trailing") }) {
                    Text(relativeTimeAgo(item.lifecycleUpdatedAt))
                    onDownload?.takeUnless { item.isDisc }?.let { download ->
                        IconButton("bi-download", "Download ${item.fileName}", tooltip = DOWNLOAD_FILE) {
                            it.stopPropagation()
                            download(item.mediaLinkId)
                        }
                    }
                }
            }
        }
    }
}

/** @param from See [fileAddress]. */
@Composable
fun ItemDrillIn(
    mediaLinkId: MediaLinkId,
    from: String? = null,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val pager = rememberActivityPager<ItemDetailView, Unit>("item", mediaLinkId, itemFilter = { it.mediaLinkId == mediaLinkId }) {
        CursorPage(listOf(client.activity.itemDetail(mediaLinkId)), null)
    }
    val page by pager.state.collectAsState()

    Button({
        classes("as-back-btn")
        onClick { router.navigate(filesAddress() + from?.let { "/$it" }.orEmpty()) }
    }) {
        anystream.components.activity.BiIcon("bi-chevron-left")
        Text(if (from == null) OverviewPage.FILES.title else "Folder")
    }

    val view = page.items.firstOrNull()
    if (view == null) {
        if (!page.failed) ItemLoading()
        PageControls(pager, page, showLoading = false)
        return
    }
    val item = view.summary
    val isEpisode = view.mediaKind == MediaKind.TV
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    var matching by remember(item.mediaLinkId) { mutableStateOf(false) }
    var busy by remember(item.mediaLinkId) { mutableStateOf(false) }

    fun act(request: suspend () -> Unit) {
        scope.launch {
            busy = true
            try {
                request()
                client.activityStore.invalidate(item.libraryId)
            } finally {
                busy = false
            }
        }
    }
    Div({
        classes("as-item-detail")
        attr("aria-busy", page.loading.toString())
    }) {
        Div({ classes("as-item-overview") }) {
            Div({ classes("as-item-detail-meta") }) {
                Span { Text(item.libraryName.orEmpty()) }
                ItemStatePill(item.verbState)
            }
            H1({ classes("as-screen-title") }) {
                Text(item.metadataTitle ?: item.fileName)
            }
            if (item.metadataTitle != null) {
                Div({ classes("as-item-drill-path") }) { Text(item.fileName) }
            }
            view.match?.let { MatchedEpisodesCard(it) }
            view.lastChange?.let { change ->
                Div({ classes("as-item-last-change") }) { Text("${change.describe()} · ${relativeTimeAgo(change.at)}") }
            }
            item.problems.forEach { problem ->
                ProblemCard(
                    problem,
                    busy = busy || item.verbState == ItemVerbState.IN_FLIGHT,
                    onRetry = {
                        act {
                            toaster.submit(
                                CommandAction.RetryProcessing,
                                item.metadataTitle ?: item.fileName,
                                ToastAction("View file status", fileAddress(item.mediaLinkId.value)),
                            ) { client.activity.retryProblem(problem.id) }
                        }
                    },
                    onMatch = { matching = true },
                    matchLabel = if (isEpisode) "Choose episode" else ProblemFix.Match.label,
                    onConfirm = {
                        act {
                            try {
                                client.activity.dismissProblem(problem.id)
                                toaster.show("Match kept", ToastLevel.Success, item.metadataTitle)
                            } catch (e: CancellationException) {
                                throw e
                            } catch (_: Exception) {
                                toaster.show("Couldn't keep the match", ToastLevel.Error, "Try again.")
                            }
                        }
                    },
                )
            }
            ItemActions(item, isEpisode, view.mediaKind == MediaKind.MOVIE || isEpisode, matching, onMatchingChange = {
                matching = it
            }) { client.activityStore.invalidate(item.libraryId) }
        }
        anystream.components.activity.Disclosure("Technical details") {
            Div({ classes("as-item-diagnostics") }) {
                H3 { Text("File location") }
                P({ classes("as-diagnostic-path") }) { Text(item.filePath) }
            }
        }
        PageControls(pager, page, showLoading = false)
    }
}

@Composable
internal fun ItemLoading() {
    Div({
        classes("as-item-loading")
        attr("role", "status")
        attr("aria-label", "Loading file details")
    }) {
        repeat(3) { Div({ classes("as-skeleton-line") }) }
    }
}
