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
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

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
