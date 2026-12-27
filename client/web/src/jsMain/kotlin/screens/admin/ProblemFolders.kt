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
import androidx.compose.runtime.key
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.filesLabel
import anystream.client.util.nextStep
import anystream.client.util.seasonsLabel
import anystream.components.CardImage
import anystream.components.PosterImage
import anystream.components.activity.BiIcon
import anystream.components.activity.PageControls
import anystream.components.activity.libraryTypeMeta
import anystream.components.activity.rememberActivityPager
import anystream.components.media.count
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.ProblemCode
import anystream.models.api.ItemVerbState
import anystream.models.api.ProblemGroupListView
import anystream.models.api.ProblemGroupTitle
import anystream.models.api.ProblemGroupView
import anystream.screens.settings.fileProblemAddress
import anystream.util.relativeTimeUntil
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * The shows and folders with problems in all libraries, or only in [libraryId] or the library folder [directoryId].
 *
 * @param from See [fileAddress].
 */
@Composable
fun ProblemFolders(
    directoryId: DirectoryId?,
    problem: ProblemCode?,
    from: String? = null,
    libraryId: LibraryId? = null,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val pager = rememberActivityPager<ProblemGroupListView, Int>(
        "problem-folders",
        libraryId,
        directoryId,
        problem,
        libraryId = libraryId,
    ) { offset ->
        val groups = client.activity.problemGroups(libraryId, directoryId, problem, limit = 25, offset = offset)
        CursorPage(listOf(groups), groups.nextOffset)
    }
    val page by pager.state.collectAsState()
    // The order can change between two pages.
    val groups = page.items.flatMap { it.groups }.distinctBy { it.id }

    if (page.loading && page.items.isEmpty()) ItemLoading()
    if (groups.isNotEmpty()) {
        val latest = page.items.last()
        P({ classes("as-activity-toolbar-count") }) { Text("${count(latest.total, "folder")} · ${count(latest.files, "file")}") }
        Div({ classes("as-item-table") }) {
            groups.forEach { group -> key(group.id) { ProblemFolderRow(group) { router.navigate(group.address(from)) } } }
        }
    } else if (page.items.isNotEmpty() && problem == null) {
        // Files whose processing was canceled aren't ready, but have no problem.
        FileList(ItemVerbState.ATTENTION, null, directoryId, from, libraryId = libraryId)
    } else if (page.items.isNotEmpty()) {
        Div({ classes("as-item-table") }) {
            Div({ classes("as-attention-empty") }) {
                BiIcon("bi-check2-circle")
                H3 { Text("No files need attention") }
            }
        }
    }
    PageControls(pager, page, showLoading = groups.isNotEmpty())
}

/** Files without a folder don't have a [ProblemGroupView.directoryId]. */
private val ProblemGroupView.id: String?
    get() = directoryId?.value ?: mediaLinkId?.value

/** A single file has everything on its own page. */
private fun ProblemGroupView.address(from: String?): String =
    mediaLinkId?.let { fileAddress(it, from) } ?: fileProblemAddress(directoryId?.value.orEmpty())

@Composable
private fun ProblemFolderRow(
    group: ProblemGroupView,
    onOpen: () -> Unit,
) {
    Div({
        classes("as-problem-folder", "clickable")
        attr("role", "link")
        attr("tabindex", "0")
        onKeyDown { if (it.key == "Enter") onOpen() }
        onClick { onOpen() }
    }) {
        ProblemFolderPoster(group)
        Div({ classes("as-problem-folder-text") }) {
            Div({ classes("as-item-title") }) { Text(group.name) }
            Div({ classes("as-item-hint") }) { Text("${group.title.describe()} · ${group.libraryName}") }
            Div({ classes("as-item-hint") }) { Text(group.describeProblems()) }
        }
        Div({ classes("as-problem-folder-status") }) {
            Text(
                when {
                    group.processing == group.files -> "Processing…"
                    group.processing > 0 -> "Processing ${count(group.processing, "file")}…"
                    else -> group.nextStep()
                },
            )
            group.retryAt?.takeIf { group.processing == 0 }?.let {
                Span({ classes("as-item-hint") }) { Text("Retrying automatically ${relativeTimeUntil(it)}") }
            }
        }
        BiIcon("bi-chevron-right")
    }
}

@Composable
internal fun ProblemFolderPoster(group: ProblemGroupView) {
    Div({ classes("as-problem-folder-poster") }) {
        PosterImage(listOfNotNull(group.title?.let { CardImage(it.metadataId) }), "", 120, libraryTypeMeta(group.mediaKind).icon)
    }
}

internal fun ProblemGroupTitle?.describe(): String =
    if (this == null) "No title known" else "Matched with $title" + year?.let { " ($it)" }.orEmpty()

internal fun ProblemGroupView.describeProblems(): String {
    val counts = problems.entries.sortedByDescending { it.value }.map { (code, count) -> code.filesLabel(count) }
    return (counts + listOfNotNull(seasonsLabel(seasons))).joinToString(" · ")
}
