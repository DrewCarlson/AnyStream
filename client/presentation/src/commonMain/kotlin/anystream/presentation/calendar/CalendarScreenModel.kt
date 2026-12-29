/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.calendar

import anystream.models.api.CalendarKind
import anystream.models.api.CalendarScope
import anystream.presentation.core.ScreenModel
import anystream.presentation.newepisodes.NewEpisodesScreenModel
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.yearMonth

enum class CalendarView(
    val label: String,
) {
    /** What has arrived, see [CalendarScreenModel.newEpisodes]. */
    NEW_EPISODES("New episodes"),
    AGENDA("Agenda"),
    WEEK("Week"),
    MONTH("Month"),
}

/** How far a month is. What was loaded before stays while it's loaded again. */
data class CalendarMonth(
    val isLoaded: Boolean = false,
    /** Nothing of it is there, and it isn't loaded anymore until somebody tries again. */
    val hasFailed: Boolean = false,
    /** The first day after the month with a release, for months without any. */
    val nextDate: LocalDate? = null,
)

data class CalendarDay(
    val date: LocalDate,
    /** Like "Today" or "Fri, Jan 8". */
    val label: String,
    val items: List<CalendarItem>,
)

/** The days that have releases, in their order. It starts with today, and grows in both directions. */
data class CalendarAgenda(
    /** Null until the first ones are loaded. Empty when nothing is known from today on. */
    val days: List<CalendarDay>? = null,
    val hasEarlier: Boolean = false,
    val hasLater: Boolean = false,
    val isLoading: Boolean = false,
    /** Whether some of the days couldn't be loaded. */
    val hasFailed: Boolean = false,
)

data class CalendarScreenModel(
    /** The list of what has arrived. It also shows whether there is something new that belongs above the calendar. */
    val newEpisodes: NewEpisodesScreenModel,
    /** Older servers have no calendar, then there is only the list of new episodes, without a switch. */
    val isSupported: Boolean = true,
    /** Where the user is. It changes at midnight. */
    val today: LocalDate,
    val firstDayOfWeek: DayOfWeek = DayOfWeek.MONDAY,
    /** What was used last on this device, null for the one that fits the window. */
    val view: CalendarView? = null,
    val scope: CalendarScope = CalendarScope.ALL,
    /** Never empty. */
    val kinds: Set<CalendarKind> = CalendarKind.entries.toSet(),
    /** The day that is open, which also decides about the month and week. */
    val selected: LocalDate = today,
    /** Those that have releases, of all months that were loaded. */
    val days: Map<LocalDate, List<CalendarItem>> = emptyMap(),
    /** The selected one and those beside it are loaded by themselves. */
    val months: Map<YearMonth, CalendarMonth> = emptyMap(),
    val agenda: CalendarAgenda = CalendarAgenda(),
    val onSetView: (CalendarView) -> Unit = {},
    val onSetScope: (CalendarScope) -> Unit = {},
    /** Without any kind, nothing changes. */
    val onSetKinds: (Set<CalendarKind>) -> Unit = {},
    /** Also changes the month and week when the day is in another one. */
    val onSelect: (LocalDate) -> Unit = {},
    /** Forward, or back with a negative number. */
    val onMoveMonths: (Int) -> Unit = {},
    val onMoveWeeks: (Int) -> Unit = {},
    val onToday: () -> Unit = {},
    val onLoadEarlier: () -> Unit = {},
    val onLoadLater: () -> Unit = {},
    val onRetry: () -> Unit = {},
) : ScreenModel {
    val month: YearMonth get() = selected.yearMonth

    /** How far the [month] is. */
    val monthState: CalendarMonth get() = months[month] ?: CalendarMonth()

    val selectedItems: List<CalendarItem> get() = days[selected].orEmpty()

    /** Whether the [month] is loaded and has no releases. */
    val isMonthEmpty: Boolean get() = monthState.isLoaded && days.keys.none { it.yearMonth == month }

    /** For the filter button. */
    val isFiltered: Boolean get() = scope != CalendarScope.ALL || kinds.size < CalendarKind.entries.size
}
