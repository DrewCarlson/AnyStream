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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.presentation.calendar.CalendarScreenModel
import anystream.screens.Loading
import kotlinx.browser.document
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Text
import web.intersection.IntersectionObserver
import web.intersection.IntersectionObserverInit

/** So many screens before the end the next days are loaded. */
private const val LOAD_AHEAD = "0px 0px 100% 0px"

private class KeptPlace(
    val id: String,
    val top: Double,
)

/** The days that have releases, from today on. */
@Composable
internal fun CalendarAgendaView(model: CalendarScreenModel) {
    val agenda = model.agenda
    val days = agenda.days
    var keptPlace by remember { mutableStateOf<KeptPlace?>(null) }
    if (agenda.hasEarlier) {
        Button({
            classes("as-btn-ghost", "as-agenda-earlier")
            type(ButtonType.Button)
            if (agenda.isLoading) disabled()
            onClick {
                keptPlace = days?.firstOrNull()?.let { first ->
                    val id = "day-${first.date}"
                    document.getElementById(id)?.let { KeptPlace(id, it.getBoundingClientRect().top) }
                }
                model.onLoadEarlier()
            }
        }) { Text("Earlier") }
    }
    when {
        days == null && agenda.hasFailed -> return ErrorState(COULD_NOT_LOAD, onRetry = model.onRetry)

        days == null -> return Loading {
            repeat(3) {
                Div({ classes("as-agenda-day") }) {
                    Div({ classes("as-agenda-label") }) { Div({ classes("as-poster-skeleton-line", "as-shimmer") }) }
                    CalendarCardsSkeleton(it + 1)
                }
            }
        }

        days.isEmpty() -> EmptyState("bi-calendar-event", "Nothing is coming up")
    }
    Div({ classes("as-agenda") }) {
        days.forEach { day ->
            key(day.date) {
                Section({
                    classes("as-agenda-day")
                    if (day.date == model.today) classes("is-today")
                    if (day.date < model.today) classes("is-past")
                    attr("aria-labelledby", "day-${day.date}")
                }) {
                    Div({ classes("as-agenda-label") }) { H2({ id("day-${day.date}") }) { Text(day.label) } }
                    CalendarCards(day.items)
                }
            }
        }
    }
    // The new days are above what the user looks at, which stays where it is.
    LaunchedEffect(days.firstOrNull()?.date) {
        val place = keptPlace ?: return@LaunchedEffect
        keptPlace = null
        // Until the browser has laid them out.
        delay(1)
        val element = document.getElementById(place.id) ?: return@LaunchedEffect
        val moved = element.getBoundingClientRect().top - place.top
        element.scrollParent()?.let { it.scrollTop += moved }
    }
    if (agenda.hasFailed) {
        ErrorBar(COULD_NOT_LOAD, model.onRetry)
    } else if (agenda.hasLater) {
        LoadsLater(agenda.isLoading, days.size, model.onLoadLater)
    }
}

/** At the end of the days, loads the next ones when it comes close. */
@Composable
private fun LoadsLater(
    isLoading: Boolean,
    shownDays: Int,
    onLoad: () -> Unit,
) {
    var isClose by remember { mutableStateOf(false) }
    val currentOnLoad by rememberUpdatedState(onLoad)
    LaunchedEffect(isClose, isLoading, shownDays) { if (isClose && !isLoading) currentOnLoad() }
    Loading {
        Div({ classes("as-agenda-day") }) {
            DisposableEffect(Unit) {
                val observer = IntersectionObserver(
                    { entries, _ -> isClose = entries.last().isIntersecting },
                    IntersectionObserverInit(rootMargin = LOAD_AHEAD),
                )
                observer.observe(scopeElement.unsafeCast<web.dom.Element>())
                onDispose { observer.disconnect() }
            }
            Div({ classes("as-agenda-label") })
            CalendarCardsSkeleton(1)
        }
    }
}
