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

import anystream.models.ReleaseDateType
import anystream.models.api.CalendarEntry
import anystream.presentation.statistics.MONTH_NAMES
import anystream.presentation.statistics.shortMonth
import anystream.presentation.statistics.weekday
import anystream.presentation.statistics.weekdayName
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.YearMonth
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus

/** Like "December 2026". */
val YearMonth.label: String get() = "${MONTH_NAMES[month.number - 1]} $year"

/** Like "Fri". */
val DayOfWeek.shortLabel: String get() = weekdayName(ordinal + 1).take(3)

/** Like "Today", "Tomorrow" or "Fri, Jan 8", with the year when it is another one. */
fun LocalDate.toCalendarDay(today: LocalDate): String =
    when (this) {
        today -> "Today"
        today.minus(1, DateTimeUnit.DAY) -> "Yesterday"
        today.plus(1, DateTimeUnit.DAY) -> "Tomorrow"
        else -> "${dayOfWeek.shortLabel}, ${shortDate(today)}"
    }

/** Like "Jan 8", with the year when it is another one. */
private fun LocalDate.shortDate(today: LocalDate): String = "${shortMonth(month.number)} $day" + if (year == today.year) "" else ", $year"

/** For screen readers, like "Friday, January 8, 3 releases". */
fun LocalDate.toSpokenDay(releases: Int): String {
    val count = when (releases) {
        0 -> "no releases"
        1 -> "1 release"
        else -> "$releases releases"
    }
    return "${weekdayName(weekday)}, ${MONTH_NAMES[month.number - 1]} $day, $count"
}

/** Like "Dec 28 – Jan 3, 2027", the days of a week. */
fun List<LocalDate>.toWeekLabel(): String {
    val first = first()
    val last = last()
    val start = "${shortMonth(first.month.number)} ${first.day}" + if (first.year == last.year) "" else ", ${first.year}"
    val end = if (first.month == last.month) "${last.day}" else "${shortMonth(last.month.number)} ${last.day}"
    return "$start – $end, ${last.year}"
}

/** Like "Next release: Mar 3", or null when none is known. */
fun LocalDate?.toNextRelease(today: LocalDate): String? = this?.let { "Next release: ${it.shortDate(today)}" }

internal fun List<CalendarEntry>.releasesText(): String = map { it.release.label }.distinct().joinToString(" · ")

private val ReleaseDateType?.label: String
    get() = when (this) {
        ReleaseDateType.CINEMA -> "In cinemas"
        ReleaseDateType.DIGITAL -> "Digital"
        ReleaseDateType.DISC -> "Disc"
        ReleaseDateType.PREMIERE -> "Premiere"
        ReleaseDateType.TV -> "TV"
        ReleaseDateType.OTHER, null -> "Release"
    }

/** Like "S1 · E2 · Pilot" or "S2 · E1–E8". */
internal fun List<CalendarEntry>.episodesText(): String {
    val numbers = mapNotNull { it.episode }.distinct().sorted()
    val isRow = numbers.size == size && numbers.last() - numbers.first() == size - 1
    val episodes = when {
        size == 1 -> numbers.firstOrNull()?.let { "E$it" }
        isRow -> "E${numbers.first()}–E${numbers.last()}"
        else -> "$size episodes"
    }
    return listOfNotNull(first().season?.let { "S$it" }, episodes, singleOrNull()?.title?.ifEmpty { null }).joinToString(" · ")
}
