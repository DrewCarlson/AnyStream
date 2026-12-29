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
package anystream.screens.calendar

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.PosterImage
import anystream.components.activity.BiIcon
import anystream.models.api.CalendarKind
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarState
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

internal val CalendarItem.url: String get() = "/media/$opens"

/** For where there is only room for the title. */
internal val CalendarItem.summary: String get() = listOfNotNull(title, details, tag, status).joinToString("\n")

internal val CalendarItem.spokenSummary: String get() = summary.replace("\n", ", ")

private val CalendarState.icon: String
    get() = when (this) {
        CalendarState.AVAILABLE -> "bi-check-circle-fill"
        CalendarState.DOWNLOADING -> "bi-arrow-down-circle-fill"
        CalendarState.MONITORED -> "bi-eye"
        CalendarState.MISSING -> "bi-exclamation-circle-fill"
        CalendarState.UPCOMING -> "bi-clock"
        CalendarState.NOT_AVAILABLE -> "bi-dash-circle"
    }

/** For the colors in the styles. */
internal val CalendarState.style: String get() = "is-" + name.lowercase().replace('_', '-')

@Composable
internal fun StateIcon(state: CalendarState) = BiIcon(state.icon, listOf("as-calendar-state", state.style))

@Composable
internal fun CalendarPoster(
    item: CalendarItem,
    width: Int,
) {
    PosterImage(
        images = listOf(CardImage(item.posterId)),
        title = "",
        width = width,
        icon = if (item.kind == CalendarKind.MOVIE) "bi-film" else "bi-tv",
    )
}

/** Titles with everything that is known about them. */
@Composable
internal fun CalendarCards(items: List<CalendarItem>) {
    Ul({ classes("as-calendar-cards") }) {
        items.forEach { item -> key(item.key) { Li { CalendarCard(item) } } }
    }
}

@Composable
private fun CalendarCard(item: CalendarItem) {
    Div({ classes("as-calendar-card") }) {
        Div({
            classes("as-calendar-poster")
            attr("aria-hidden", "true")
        }) { CalendarPoster(item, 160) }
        Div({ classes("as-calendar-text") }) {
            // Pressing the card anywhere opens it, see the styles.
            H3 { CardLink(item.url, {}) { Text(item.title) } }
            P { Text(item.details) }
            Div({ classes("as-calendar-status") }) {
                StateIcon(item.state)
                Span { Text(item.status) }
                item.tag?.let { Span({ classes("as-list-tag") }) { Text(it) } }
                if (item.isNew) Span({ classes("as-list-tag", "is-new") }) { Text("New") }
            }
        }
    }
}

@Composable
internal fun CalendarCardsSkeleton(count: Int = 3) {
    Div({
        classes("as-calendar-cards")
        attr("aria-hidden", "true")
    }) { repeat(count) { Div({ classes("as-calendar-card", "as-shimmer") }) } }
}
