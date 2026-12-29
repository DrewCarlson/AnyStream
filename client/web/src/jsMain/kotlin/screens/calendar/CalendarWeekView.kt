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
import androidx.compose.runtime.remember
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.shortLabel
import anystream.presentation.calendar.toNextRelease
import anystream.presentation.calendar.toSpokenDay
import anystream.presentation.calendar.toWeekLabel
import anystream.presentation.calendar.week
import kotlinx.datetime.LocalDate
import kotlinx.datetime.yearMonth
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

@Composable
internal fun CalendarWeekView(
    model: CalendarScreenModel,
    size: CalendarSize,
) {
    val isNarrow = size == CalendarSize.NARROW
    val week = remember(model.selected, model.firstDayOfWeek) { model.selected.week(model.firstDayOfWeek) }
    // A week can be in two months.
    val months = week.map { it.yearMonth }.distinct().map { model.months[it] }
    val isEmpty = months.all { it?.isLoaded == true } && week.none { it in model.days }
    val nothing = @Composable {
        if (isEmpty) {
            val next = model.nextAfter(week.last())
            NothingReleased("Nothing comes out this week.", next.toNextRelease(model.today)) { next?.let(model.onSelect) }
        }
    }
    CalendarNavigation(
        title = week.toWeekLabel(),
        unit = "week",
        isAtToday = if (isNarrow) model.selected == model.today else model.today in week,
        onMove = model.onMoveWeeks,
        onToday = model.onToday,
        notice = { if (!isNarrow) nothing() },
    )
    if (months.any { it?.hasFailed == true }) ErrorBar(COULD_NOT_LOAD, model.onRetry)
    if (isNarrow) {
        DayPicker(model, listOf(week), onMove = model.onMoveWeeks)
        if (isEmpty) nothing() else SelectedDay(model)
        return
    }
    Div({
        classes("as-week")
        attr("role", "group")
        attr("aria-label", week.toWeekLabel())
    }) {
        week.forEach { date -> key(date) { WeekDay(model, date) } }
    }
}

private fun CalendarScreenModel.nextAfter(day: LocalDate): LocalDate? =
    days.keys.filter { it > day && it.yearMonth == day.yearMonth }.minOrNull() ?: months[day.yearMonth]?.nextDate

@Composable
private fun WeekDay(
    model: CalendarScreenModel,
    date: LocalDate,
) {
    val items = model.days[date].orEmpty()
    Div({
        classes("as-week-day")
        if (date == model.today) classes("is-today")
        if (date < model.today) classes("is-past")
    }) {
        H3({
            attr("aria-label", date.toSpokenDay(items.size))
            if (date == model.today) attr("aria-current", "date")
        }) {
            Span { Text(date.dayOfWeek.shortLabel) }
            Span({ classes("as-month-number") }) { Text(date.day.toString()) }
        }
        if (items.isEmpty() && model.isLoading(date)) {
            Div({
                classes("as-poster", "as-shimmer")
                attr("aria-hidden", "true")
            })
        }
        if (items.isNotEmpty()) Ul { items.forEach { item -> key(item.key) { Li { WeekTitle(item) } } } }
    }
}

@Composable
private fun WeekTitle(item: CalendarItem) {
    CardLink(item.url, {
        classes("as-week-title")
        attr("title", item.summary)
        attr("aria-label", item.spokenSummary)
    }) {
        Div({ classes("as-poster") }) {
            CalendarPoster(item, 300)
            if (item.isNew) Span({ classes("as-list-tag", "is-new") }) { Text("New") }
        }
        Div({ classes("as-week-title-name") }) { Text(item.title) }
        Div({ classes("as-week-title-details") }) { Text(item.details) }
        item.tag?.let { Div({ classes("as-week-title-details") }) { Text(it) } }
        Div({ classes("as-calendar-status") }) {
            StateIcon(item.state)
            Span { Text(item.status) }
        }
    }
}
