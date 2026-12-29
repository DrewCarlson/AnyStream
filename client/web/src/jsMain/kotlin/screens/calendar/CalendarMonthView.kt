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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.components.CardLink
import anystream.components.ErrorBar
import anystream.components.IconButton
import anystream.libs.PopperElement
import anystream.libs.popperOptions
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.label
import anystream.presentation.calendar.shortLabel
import anystream.presentation.calendar.toCalendarDay
import anystream.presentation.calendar.toNextRelease
import anystream.presentation.calendar.toSpokenDay
import anystream.presentation.calendar.weekdaysFrom
import anystream.presentation.calendar.weeks
import anystream.util.ExternalClickMask
import anystream.util.onSwipe
import kotlinx.browser.document
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.yearMonth
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

private const val DOTS_MAX = 3
internal const val COULD_NOT_LOAD = "Couldn't load the calendar"

@Composable
internal fun CalendarMonthView(
    model: CalendarScreenModel,
    size: CalendarSize,
    titlesPerDay: Int,
) {
    val isNarrow = size == CalendarSize.NARROW
    val nextDate = model.monthState.nextDate
    val nothing = @Composable {
        if (model.isMonthEmpty) {
            NothingReleased("Nothing comes out this month.", nextDate.toNextRelease(model.today)) { nextDate?.let(model.onSelect) }
        }
    }
    CalendarNavigation(
        title = model.month.label,
        unit = "month",
        isAtToday = if (isNarrow) model.selected == model.today else model.month == model.today.yearMonth,
        onMove = model.onMoveMonths,
        onToday = model.onToday,
        notice = { if (!isNarrow) nothing() },
    )
    if (model.monthState.hasFailed) ErrorBar(COULD_NOT_LOAD, model.onRetry)
    val weeks = remember(model.month, model.firstDayOfWeek) { model.month.weeks(model.firstDayOfWeek) }
    if (isNarrow) {
        DayPicker(model, weeks, onMove = model.onMoveMonths)
        if (model.isMonthEmpty) nothing() else SelectedDay(model)
    } else {
        MonthGrid(model, weeks, size, titlesPerDay)
    }
}

internal fun CalendarScreenModel.isLoading(day: LocalDate): Boolean =
    months[day.yearMonth].let {
        it?.isLoaded != true &&
            it?.hasFailed != true
    }

@Composable
private fun WeekdayNames(firstDayOfWeek: DayOfWeek) {
    Div({
        classes("as-month-weekdays")
        attr("aria-hidden", "true")
    }) { weekdaysFrom(firstDayOfWeek).forEach { day -> Div { Text(day.shortLabel) } } }
}

private class OpenDay(
    val date: LocalDate,
    val anchor: HTMLElement,
    val opener: HTMLElement,
)

@Composable
private fun MonthGrid(
    model: CalendarScreenModel,
    weeks: List<List<LocalDate>>,
    size: CalendarSize,
    titlesPerDay: Int,
) {
    var openDay by remember(model.month) { mutableStateOf<OpenDay?>(null) }
    WeekdayNames(model.firstDayOfWeek)
    Div({
        classes("as-month")
        if (size == CalendarSize.WIDE) classes("has-posters")
        if (titlesPerDay > (if (size == CalendarSize.WIDE) 2 else 3)) classes("is-tall")
        attr("role", "group")
        attr("aria-label", model.month.label)
    }) {
        weeks.flatten().forEach { date ->
            key(date) {
                MonthDay(model, date, size, titlesPerDay, isOpen = openDay?.date == date) { anchor, opener ->
                    openDay = if (openDay?.date == date) null else OpenDay(date, anchor, opener)
                }
            }
        }
    }
    openDay?.let { day ->
        val items = model.days[day.date].orEmpty()
        key(day) {
            if (items.isNotEmpty()) DayPopover(day, day.date.toCalendarDay(model.today), items, onClose = { openDay = null })
        }
    }
}

@Composable
private fun MonthDay(
    model: CalendarScreenModel,
    date: LocalDate,
    size: CalendarSize,
    titlesPerDay: Int,
    isOpen: Boolean,
    onOpen: (anchor: HTMLElement, opener: HTMLElement) -> Unit,
) {
    val items = model.days[date].orEmpty()
    val open: (Event) -> Unit = { event ->
        // Otherwise it counts as a click outside of the day that is already open.
        event.stopPropagation()
        val button = event.currentTarget as HTMLElement
        (button.closest(".as-month-day") as? HTMLElement)?.let { onOpen(it, button) }
    }
    Div({
        classes("as-month-day")
        if (date == model.today) classes("is-today")
        if (date < model.today) classes("is-past")
        if (date.yearMonth != model.month) classes("is-outside")
        if (isOpen) classes("is-open")
    }) {
        if (items.isEmpty()) {
            Span({
                classes("as-month-number")
                if (date == model.today) attr("aria-current", "date")
            }) { Text(date.day.toString()) }
        } else {
            Button({
                classes("as-month-number")
                type(ButtonType.Button)
                if (date == model.today) attr("aria-current", "date")
                attr("aria-label", date.toSpokenDay(items.size))
                attr("aria-haspopup", "dialog")
                attr("aria-expanded", isOpen.toString())
                onClick { open(it.nativeEvent) }
            }) { Text(date.day.toString()) }
        }
        if (items.isEmpty() && model.isLoading(date)) {
            // Not in every day, as most of them stay empty.
            if (date.day % 3 != 1) {
                Div({
                    classes("as-month-skeleton", "as-shimmer")
                    attr("aria-hidden", "true")
                })
            }
            return@Div
        }
        if (items.isEmpty()) return@Div
        Ul {
            items.take(titlesPerDay).forEach { item -> key(item.key) { Li { MonthTitle(item, hasPoster = size == CalendarSize.WIDE) } } }
        }
        val more = items.size - titlesPerDay
        if (more > 0) {
            Button({
                classes("as-month-more")
                type(ButtonType.Button)
                // The number of the day opens the same.
                attr("tabindex", "-1")
                onClick { open(it.nativeEvent) }
            }) { Text("+$more more") }
        }
    }
}

@Composable
private fun MonthTitle(
    item: CalendarItem,
    hasPoster: Boolean,
) {
    CardLink(item.url, {
        classes("as-month-title")
        attr("title", item.summary)
        attr("aria-label", item.spokenSummary)
    }) {
        if (hasPoster) Div({ classes("as-calendar-poster") }) { CalendarPoster(item, 80) }
        if (hasPoster) {
            Div({ classes("as-month-title-text") }) {
                Div { Text(item.title) }
                Div({ classes("as-month-title-details") }) {
                    StateIcon(item.state)
                    Span { Text(item.details) }
                }
            }
        } else {
            StateIcon(item.state)
            Div({ classes("as-month-title-text") }) { Div { Text(item.title) } }
        }
    }
}

/** All titles of a day of the grid. */
@Composable
private fun DayPopover(
    day: OpenDay,
    title: String,
    items: List<CalendarItem>,
    onClose: () -> Unit,
) {
    val currentOnClose by rememberUpdatedState(onClose)

    fun close() {
        val hadFocus = document.activeElement?.closest(".as-day-popover") != null
        currentOnClose()
        if (hadFocus) day.opener.focusInPlace()
    }

    DisposableEffect(Unit) {
        val keyHandler: (Event) -> Unit = { if ((it as? KeyboardEvent)?.key == "Escape") close() }
        document.addEventListener("keydown", keyHandler)
        onDispose { document.removeEventListener("keydown", keyHandler) }
    }
    PopperElement(day.anchor, popperOptions(placement = "right-start"), attrs = { classes("as-day-popover-place") }) {
        Div({
            classes("as-day-popover")
            attr("role", "dialog")
            attr("aria-label", title)
            tabIndex(-1)
            ref { element ->
                // Popper hasn't moved it yet, scrolling to it would make the page jump.
                element.focusInPlace()
                val mask = ExternalClickMask(element) { currentOnClose() }
                mask.attachListener()
                onDispose { mask.detachListener() }
            }
        }) {
            Div({ classes("as-day-popover-header") }) {
                H2 { Text(title) }
                IconButton("bi-x-lg", "Close") { close() }
            }
            CalendarCards(items)
        }
    }
}

private fun HTMLElement.focusInPlace() {
    asDynamic().focus(js("({ preventScroll: true })"))
}

/** Days with a dot for each title, up to three. Moving a finger to the side goes to the days before or after. */
@Composable
internal fun DayPicker(
    model: CalendarScreenModel,
    weeks: List<List<LocalDate>>,
    onMove: (Int) -> Unit,
) {
    val currentOnMove by rememberUpdatedState(onMove)
    WeekdayNames(model.firstDayOfWeek)
    Div({
        classes("as-day-picker")
        attr("role", "group")
        attr("aria-label", "Day")
        ref { element ->
            element.onSwipe { isForward -> currentOnMove(if (isForward) 1 else -1) }
            onDispose { }
        }
    }) {
        weeks.flatten().forEach { date ->
            key(date) {
                val items = model.days[date].orEmpty()
                Button({
                    type(ButtonType.Button)
                    if (date == model.today) {
                        classes("is-today")
                        attr("aria-current", "date")
                    }
                    if (weeks.size > 1 && date.yearMonth != model.month) classes("is-outside")
                    attr("aria-pressed", (date == model.selected).toString())
                    attr("aria-label", date.toSpokenDay(items.size))
                    onClick { model.onSelect(date) }
                }) {
                    Span { Text(date.day.toString()) }
                    Div({ classes("as-day-dots") }) {
                        items.take(DOTS_MAX).forEach { item -> key(item.key) { Span({ classes(item.state.style) }) } }
                    }
                }
            }
        }
    }
}

/** What comes out on the day that is chosen in the [DayPicker]. */
@Composable
internal fun SelectedDay(model: CalendarScreenModel) {
    Div({ classes("as-selected-day") }) {
        H2 { Text(model.selected.toCalendarDay(model.today)) }
        when {
            model.selectedItems.isNotEmpty() -> CalendarCards(model.selectedItems)
            model.isLoading(model.selected) -> CalendarCardsSkeleton(2)
            else -> P({ classes("text-secondary") }) { Text("No releases") }
        }
    }
}
