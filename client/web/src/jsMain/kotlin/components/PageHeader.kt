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
package anystream.components

import androidx.compose.runtime.Composable
import anystream.components.activity.BiIcon
import app.softwork.routingcompose.Router
import kotlinx.browser.window
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The top of a page, with [count] ("12 titles") next to the title and [actions] at the end of the line. */
@Composable
internal fun PageHeader(
    title: String,
    count: String? = null,
    hasBackButton: Boolean = false,
    actions: (@Composable () -> Unit)? = null,
) {
    Div({ classes("as-page-header") }) {
        if (hasBackButton) {
            val router = Router.current
            IconButton("bi-chevron-left", "Back", tooltipPlacement = "bottom") { goBack(router) }
        }
        H1 { Text(title) }
        if (count != null) {
            Span({
                classes("as-page-count")
                attr("role", "status")
            }) { Text(count) }
        }
        if (actions != null) Div({ classes("as-page-actions") }) { actions() }
    }
}

/** To the page before, or home when the address was opened directly. */
internal fun goBack(router: Router) {
    if (window.history.length > 1) window.history.back() else router.navigate("/home")
}

/** The title of a part of a page. With [url] it leads to all of it, [titleId] is for `aria-labelledby`. */
@Composable
internal fun SectionHeader(
    title: String,
    url: String? = null,
    titleId: String? = null,
    trailing: @Composable () -> Unit = {},
) {
    Div({ classes("as-section-header") }) {
        H2({ if (titleId != null) id(titleId) }) {
            if (url == null) {
                Text(title)
            } else {
                CardLink(url, { classes("as-section-link") }) {
                    Text(title)
                    BiIcon("bi-chevron-right")
                }
            }
        }
        trailing()
    }
}
