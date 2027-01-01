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
package anystream.presentation.rename

import anystream.models.api.RENAME_PAGE_SIZE
import anystream.models.api.RenameFilter
import anystream.models.api.RenameItem
import anystream.models.api.RenameKind
import anystream.models.api.RenameMode
import anystream.models.api.RenamePage
import anystream.models.api.RenameSelection
import anystream.models.api.RenameTab

class RenameAction(
    val label: String,
    val enabled: Boolean = true,
    val primary: Boolean = false,
    val click: () -> Unit,
)

class RenameInput(
    val label: String,
    val value: String,
    val change: (String) -> Unit,
)

class RenameRow(
    val title: String,
    val detail: String? = null,
    val before: String? = null,
    val after: String? = null,
    val checked: Boolean? = null,
    val toggle: (() -> Unit)? = null,
    val input: RenameInput? = null,
    val actions: List<RenameAction> = emptyList(),
)

class RenamePanel(
    val title: String,
    val rows: List<RenameRow>,
    val footer: List<RenameAction> = emptyList(),
    val summary: String? = null,
)

private val RenameTab.label: String get() = when (this) {
    RenameTab.READY -> "Ready"
    RenameTab.UNMATCHED -> "Unmatched"
    RenameTab.REVIEW -> "Needs review"
}

private fun count(
    number: Int,
    word: String,
) = "$number $word" + if (number == 1) "" else "s"

private fun MutableList<RenameRow>.paging(
    offset: Int,
    total: Int,
    change: (Int) -> Unit,
) {
    if (total <= RENAME_PAGE_SIZE && offset == 0) return
    add(
        RenameRow(
            "${offset + 1}–${minOf(total, offset + RENAME_PAGE_SIZE)} of $total",
            actions = listOf(
                RenameAction("Previous", offset > 0) { change(offset - RENAME_PAGE_SIZE) },
                RenameAction("Next", offset + RENAME_PAGE_SIZE < total) { change(offset + RENAME_PAGE_SIZE) },
            ),
        ),
    )
}

fun RenameBrowser.panel(): RenamePanel {
    changingMode?.let { mode ->
        return RenamePanel(
            "Change naming rules?",
            listOf(RenameRow("This clears your selection and any edits.")),
            listOf(RenameAction("Clear and continue") { mode(mode) }),
        )
    }
    editing?.let { item ->
        return RenamePanel(
            "Edit name",
            listOf(
                RenameRow(
                    item.path,
                    "Only this suggestion changes.",
                    input = RenameInput("New name", text) { text = it },
                ),
            ),
            listOf(
                RenameAction("Reset") { select(RenameSelection.RESET, setOf(item.key)) },
                RenameAction("Select name", text.isNotBlank(), true, ::save),
            ),
        )
    }
    choice?.let { candidate ->
        val options = episodes
        val rows = buildList {
            add(RenameRow(candidate.title, candidate.overview, before = matching?.path))
            options?.seasons?.forEach { season ->
                add(RenameRow(season.name))
                season.episodes.forEach { episode ->
                    add(
                        RenameRow(
                            "${episode.number}. ${episode.title}",
                            episode.fileNames.takeIf { it.isNotEmpty() }?.joinToString(),
                            checked = episode in selectedEpisodes,
                            toggle = { toggle(episode) },
                        ),
                    )
                }
            }
        }
        return RenamePanel(
            "Confirm match",
            rows,
            listOf(RenameAction("Save match", options == null || selectedEpisodes.isNotEmpty(), true, ::confirmMatch)),
            "The file name stays the same.",
        )
    }
    matching?.let { item ->
        val rows = buildList {
            add(RenameRow(item.path, "Search with a different title before changing the name."))
            item.suggestions.forEach { suggestion ->
                val use = RenameAction("Use title") { text = suggestion.query }
                add(RenameRow(suggestion.query, suggestion.explanation, actions = listOf(use)))
            }
            add(
                RenameRow(
                    "Find a match",
                    input = RenameInput("Title", text) { text = it },
                    actions = listOf(RenameAction("Search", text.isNotBlank(), true, ::searchMatches)),
                ),
            )
            matches?.let { results ->
                if (results.isEmpty()) add(RenameRow("No matches found", "Try another title or year."))
                results.forEach { result ->
                    add(
                        RenameRow(
                            result.title + result.year?.let { " ($it)" }.orEmpty(),
                            result.overview,
                            actions = listOf(RenameAction("Review match") { choose(result) }),
                        ),
                    )
                }
            }
        }
        return RenamePanel("Improve match", rows, listOf(RenameAction("Rename only") { edit(item) }))
    }
    review?.let { preview ->
        val rows = buildList {
            add(
                RenameRow(
                    count(preview.files, "file") + " affected · " + count(preview.folders, "folder"),
                    "External links to old paths may stop working. AnyStream keeps your matches and watch history.",
                ),
            )
            preview.changes.forEach {
                add(RenameRow(it.root, before = it.from.ifBlank { "Create folder" }, after = it.to))
            }
            paging(preview.offset, preview.files + preview.folders, ::changes)
        }
        return RenamePanel(
            if (preview.undo) "Review undo" else "Review changes",
            rows,
            listOf(RenameAction(if (preview.undo) "Undo changes" else "Rename", primary = true, click = ::apply)),
        )
    }
    run?.let { status ->
        val heading = when {
            !status.finished -> "Renaming files"
            status.stopped -> "Rename stopped"
            status.issues.isNotEmpty() -> "Some changes need attention"
            else -> "Rename complete"
        }
        return RenamePanel(
            heading,
            listOf(
                RenameRow(
                    "${status.completed} of ${count(status.total, "group")} completed",
                    if (status.finished) null else "You can close this window and check rename history later.",
                    before = status.activePath,
                ),
            ) + status.issues.map { RenameRow(it) },
            buildList {
                if (!status.finished) add(RenameAction("Stop after this group", !status.stopped, click = ::stop))
                if (status.canUndo) add(RenameAction("Preview undo", click = ::undo))
                if (status.finished && initialScopeAvailable()) add(RenameAction("Find changes again", click = ::reload))
            },
        )
    }
    history?.let { saved ->
        return RenamePanel(
            "Rename history",
            saved
                .map { entry ->
                    RenameRow(
                        kotlin.time.Instant
                            .fromEpochMilliseconds(entry.startedAt)
                            .toString(),
                        "${entry.completed} of ${count(entry.total, "group")} completed",
                        actions = listOf(RenameAction("Details") { openRun(entry) }),
                    )
                }.ifEmpty { listOf(RenameRow("No recent renames")) },
        )
    }
    libraries?.let { choices ->
        return RenamePanel(
            "Choose a library",
            choices
                .map { library ->
                    RenameRow(library.name, actions = listOf(RenameAction("Find changes") { chooseLibrary(library) }))
                }.ifEmpty { listOf(RenameRow("No available libraries")) },
        )
    }
    val current = page ?: return RenamePanel("Rename files", emptyList())
    return listPanel(current)
}

private fun RenameBrowser.listPanel(current: RenamePage): RenamePanel {
    val rows = buildList {
        add(
            RenameRow(
                if (current.mode == RenameMode.DOWNLOAD) "Download format" else "Correct titles",
                if (showRules) current.rules.joinToString(" / ") else current.warning,
                actions = listOf(
                    RenameAction(if (showRules) "Hide rules" else "View rules") { showRules = !showRules },
                    if (current.mode == RenameMode.DOWNLOAD) {
                        RenameAction("Correct titles") { mode(RenameMode.TITLES) }
                    } else {
                        RenameAction("Download format") { mode(RenameMode.DOWNLOAD) }
                    },
                    RenameAction("History", click = ::history),
                ),
            ),
        )
        add(
            RenameRow(
                if (filter.selectedOnly) "Selected changes" else filter.tab.label,
                actions = RenameTab.entries.map { tab ->
                    val enabled = filter.tab != tab || filter.selectedOnly || filter.group != null
                    RenameAction("${tab.label} ${current.counts[tab] ?: 0}", enabled) {
                        search = ""
                        show(RenameFilter(tab))
                    }
                },
            ),
        )
        add(
            RenameRow(
                "",
                input = RenameInput("Search names", search) { search = it },
                actions = listOf(
                    RenameAction("Search") { show(filter.copy(query = search.trim(), offset = 0)) },
                    RenameAction("Refresh", click = ::reload),
                ),
            ),
        )
        if (filter.tab == RenameTab.READY && !filter.selectedOnly && current.matchingFiles > 0) {
            val files = current.items
                .filter { it.kind == RenameKind.VIDEO }
                .map { it.key }
                .toSet()
            val selected = files.all { it in current.selected }
            add(
                RenameRow(
                    "File names",
                    "Select folders separately. Renaming a folder moves every file inside it.",
                    actions = buildList {
                        if (files.isNotEmpty()) {
                            add(
                                RenameAction(if (selected) "Clear page" else "Select page") {
                                    select(if (selected) RenameSelection.EXCLUDE else RenameSelection.INCLUDE, files)
                                },
                            )
                        }
                        val selectAll = "Select all ${current.matchingFiles} matching files"
                        if (current.matchingFiles > files.size) {
                            add(
                                RenameAction(selectAll) {
                                    select(RenameSelection.ALL_MATCHING_FILES)
                                },
                            )
                        }
                    },
                ),
            )
        }
        if (current.total == 0) {
            add(
                RenameRow(
                    when {
                        filter.selectedOnly -> "Nothing selected"
                        filter.query.isNotBlank() -> "No matching names"
                        filter.tab == RenameTab.UNMATCHED -> "No unmatched files"
                        filter.tab == RenameTab.REVIEW -> "Nothing needs review"
                        else -> "No suggested changes"
                    },
                ),
            )
        }
        var group: String? = null
        for (item in current.items) {
            if (item.group != group) {
                group = item.group
                add(
                    RenameRow(
                        item.group,
                        actions = listOf(
                            RenameAction(if (filter.group == null) "Only this folder" else "All folders") {
                                show(filter.copy(group = item.group.takeIf { filter.group == null }, offset = 0))
                            },
                        ),
                    ),
                )
            }
            add(fileRow(item, item.key in current.selected))
        }
        paging(filter.offset, current.total) { show(filter.copy(offset = it)) }
    }
    return RenamePanel(
        "Rename files",
        rows,
        buildList {
            if (current.selectedCount > 0) {
                add(RenameAction("Clear") { select(RenameSelection.CLEAR) })
                add(RenameAction("Selected (${current.selectedCount})") { show(RenameFilter(selectedOnly = true)) })
                add(RenameAction("Review changes", current.warning == null, true, ::review))
            }
        },
        current.warning,
    )
}

private fun RenameBrowser.fileRow(
    item: RenameItem,
    selected: Boolean,
): RenameRow {
    val title = when (item.kind) {
        RenameKind.VIDEO -> item.title
        RenameKind.TITLE_FOLDER -> "Title folder"
        RenameKind.SEASON_FOLDER -> "Season folder"
        RenameKind.CREATE_FOLDER -> "Create folder"
    }
    val detail = listOfNotNull(
        item.note,
        item.companions.takeIf { it.isNotEmpty() }?.joinToString(),
        count(item.affected, "file").takeIf { item.kind != RenameKind.VIDEO },
    ).joinToString(" · ")
    val after = item.proposed.takeIf { it.isNotEmpty() && it != item.path.substringAfterLast('/') }
    return RenameRow(
        title,
        detail.takeIf { it.isNotEmpty() },
        item.path,
        after,
        checked = selected.takeIf { item.tab == RenameTab.READY || selected },
        toggle = { select(if (selected) RenameSelection.EXCLUDE else RenameSelection.INCLUDE, setOf(item.key)) },
        actions = buildList {
            if (item.tab == RenameTab.UNMATCHED) add(RenameAction("Improve match") { match(item) })
            if (item.canEdit) {
                add(RenameAction(if (item.tab == RenameTab.UNMATCHED) "Rename only" else "Edit") { edit(item) })
            }
        },
    )
}
