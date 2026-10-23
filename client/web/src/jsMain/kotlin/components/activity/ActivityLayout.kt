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
package anystream.components.activity

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Option
import org.jetbrains.compose.web.dom.Select
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * Small uppercase header used inside drill-ins. Optional [trailing]
 * content renders right-aligned (count, action group, etc.).
 */
@Composable
fun SectionTitle(
    label: String,
    trailing: (@Composable () -> Unit)? = null,
) {
    Div({ classes("as-activity-section-title") }) {
        H3({ classes("as-activity-section-title-text") }) { Text(label) }
        if (trailing != null) {
            Div({ classes("as-activity-section-title-trailing") }) { trailing() }
        }
    }
}

/** Labelled value tile for drill-in headers. */
@Composable
fun StatBlock(
    label: String,
    value: String,
    sub: String? = null,
    tone: StatTone = StatTone.Normal,
) {
    Div({ classes("as-activity-stat") }) {
        Div({ classes("as-activity-stat-label") }) { Text(label) }
        Div({ classes("as-activity-stat-value", "tone-${tone.name.lowercase()}") }) { Text(value) }
        if (sub != null) {
            Div({ classes("as-activity-stat-sub") }) { Text(sub) }
        }
    }
}

enum class StatTone { Good, Warn, Bad, Dim, Normal }

/** Labelled `<select>` used by the History and Tasks tab filters. */
@Composable
fun FilterSelect(
    label: String,
    value: String,
    options: List<String>,
    onChange: (String) -> Unit,
    optionLabel: (String) -> String = { if (it == "all") "All" else it },
) {
    Label(attrs = { classes("as-activity-filter") }) {
        Text(label)
        Select(attrs = {
            classes("as-activity-filter-select")
            onChange { ev ->
                val target = ev.target.unsafeCast<org.w3c.dom.HTMLSelectElement>()
                onChange(target.value)
            }
        }) {
            options.forEach { opt ->
                Option(opt, attrs = {
                    if (opt == value) attr("selected", "selected")
                }) { Text(optionLabel(opt)) }
            }
        }
    }
}

/**
 * Minimal page navigation. Renders nothing when the list fits in a single
 * page. Pair with [PagedList] / [usePaged] to slice locally.
 */
@Composable
fun Pagination(
    page: Int,
    perPage: Int,
    total: Int,
    onPage: (Int) -> Unit,
) {
    val pageCount = maxOf(1, (total + perPage - 1) / perPage)
    if (pageCount <= 1) return
    val first = if (total == 0) 0 else (page - 1) * perPage + 1
    val last = minOf(total, page * perPage)
    Div({ classes("as-activity-pagination") }) {
        Span { Text("$first–$last of $total") }
        Div({ classes("as-activity-pagination-controls") }) {
            PageBtn("bi-chevron-double-left", page <= 1, "First") { onPage(1) }
            PageBtn("bi-chevron-left", page <= 1, "Previous") { onPage(page - 1) }
            Span({ classes("as-activity-pagination-position") }) { Text("Page $page / $pageCount") }
            PageBtn("bi-chevron-right", page >= pageCount, "Next") { onPage(page + 1) }
            PageBtn("bi-chevron-double-right", page >= pageCount, "Last") { onPage(pageCount) }
        }
    }
}

@Composable
private fun PageBtn(
    icon: String,
    isDisabled: Boolean,
    title: String,
    onClick: () -> Unit,
) {
    Button({
        classes("as-activity-page-btn")
        attr("title", title)
        if (isDisabled) attr("disabled", "disabled")
        onClick { if (!isDisabled) onClick() }
    }) {
        BiIcon(icon)
    }
}

/**
 * Compose-side companion of the design's `usePaged`. Returns a (page,
 * setPage, slice) tuple over [list] sliced by [perPage].
 */
data class PagedList<T>(
    val page: Int,
    val total: Int,
    val perPage: Int,
    val slice: List<T>,
    val setPage: (Int) -> Unit,
)

@Composable
fun <T> usePaged(
    list: List<T>,
    perPage: Int,
    resetKey: Any? = null,
): PagedList<T> {
    var page by remember(resetKey, perPage) { mutableStateOf(1) }
    val total = list.size
    val pageCount = maxOf(1, (total + perPage - 1) / perPage)
    LaunchedEffect(pageCount) {
        if (page > pageCount) page = pageCount
    }
    val safe = page.coerceIn(1, pageCount)
    val from = (safe - 1) * perPage
    val to = minOf(total, safe * perPage)
    val slice = if (from < to) list.subList(from, to) else emptyList()
    return PagedList(page = safe, total = total, perPage = perPage, slice = slice) { page = it }
}
