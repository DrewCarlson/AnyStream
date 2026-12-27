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
package anystream.db.statistics

import anystream.models.api.StatsUnit
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus

private const val MAX_DAYS_BY_DAY = 62
private const val MAX_DAYS_BY_WEEK = 190

/** More can't be told apart, and nobody has to wait for centuries of days. */
private const val MAX_PARTS = 800

/** Days from [from] to [to], both are part of it. */
internal data class Period(
    val from: Int,
    val to: Int,
) {
    val days: Int get() = to - from + 1

    operator fun contains(day: Int): Boolean = day in from..to

    val isYear: Boolean get() = dateOf(from).run { month.number == 1 && day == 1 && this@Period.to == lastDayOfYear(year) }

    val isMonth: Boolean get() = dateOf(from).run { day == 1 && this@Period.to == lastDayOfMonth(this) }

    /**
     * The year or month before, or as many days.
     *
     * @param last how far this period has come, for the same part of the one before.
     */
    fun before(last: Int): Period {
        val end = minOf(to, last)
        val start = dateOf(from)
        return when {
            isYear -> {
                Period(LocalDate(start.year - 1, 1, 1).epochDay, dateOf(end).minus(1, DateTimeUnit.YEAR).epochDay)
                    // The 29 February isn't lost in a whole year.
                    .let { if (end == to) it.copy(to = from - 1) else it }
            }

            isMonth -> {
                val previous = start.minus(1, DateTimeUnit.MONTH).epochDay
                Period(previous, if (end == to) from - 1 else minOf(previous + end - from, from - 1))
            }

            else -> {
                Period(from - days, from - days + end - from)
            }
        }
    }

    /** What a [day] of the period [before] is compared with. Those that this one doesn't have are its last. */
    fun matching(day: Int): Int {
        val date = dateOf(day)
        return when {
            isYear -> date.plus(1, DateTimeUnit.YEAR).epochDay
            isMonth -> minOf(from + date.day - 1, to)
            else -> day + days
        }
    }

    /** Without gaps, those at the ends can be shorter. */
    fun split(unit: StatsUnit): List<Period> =
        buildList {
            var start = from
            while (start <= to) {
                val end = minOf(lastDay(start, unit), to)
                add(Period(start, end))
                start = end + 1
            }
        }

    /** The one that is asked for unless it has too many parts, otherwise one that fits to the length. */
    fun chooseUnit(wanted: StatsUnit?): StatsUnit {
        val lengths = mapOf(StatsUnit.DAY to 1, StatsUnit.WEEK to 7, StatsUnit.MONTH to 28, StatsUnit.QUARTER to 90)
        if (wanted != null && days / lengths.getValue(wanted) <= MAX_PARTS) return wanted
        return when {
            days <= MAX_DAYS_BY_DAY -> StatsUnit.DAY
            days <= MAX_DAYS_BY_WEEK -> StatsUnit.WEEK
            else -> StatsUnit.MONTH
        }
    }

    /** With all of the first and last [unit]. */
    fun expand(unit: StatsUnit): Period =
        when (unit) {
            StatsUnit.DAY -> this
            StatsUnit.WEEK -> Period(from - weekdayOf(from), lastDay(to, unit))
            StatsUnit.MONTH -> Period(dateOf(from).run { LocalDate(year, month, 1) }.epochDay, lastDay(to, unit))
            StatsUnit.QUARTER -> Period(dateOf(from).run { LocalDate(year, firstOfQuarter(month.number), 1) }.epochDay, lastDay(to, unit))
        }
}

/** Finds out quickly which of the [parts] a day belongs to, which follow each other without gaps. */
internal class PartsOfPeriod(
    val parts: List<Period>,
) {
    private val first = parts.first().from
    private val numbers = parts.flatMapIndexed { index, part -> List(part.days) { index } }.toIntArray()

    /** [UNKNOWN] when it is outside. */
    operator fun get(day: Int): Int = numbers.getOrElse(day - first) { UNKNOWN }
}

private fun lastDay(
    start: Int,
    unit: StatsUnit,
): Int =
    when (unit) {
        StatsUnit.DAY -> start
        StatsUnit.WEEK -> start + 6 - weekdayOf(start)
        StatsUnit.MONTH -> lastDayOfMonth(dateOf(start))
        StatsUnit.QUARTER -> dateOf(start).run { lastDayOfMonth(LocalDate(year, firstOfQuarter(month.number) + 2, 1)) }
    }

private fun firstOfQuarter(month: Int): Int = (month - 1) / 3 * 3 + 1

private fun lastDayOfMonth(date: LocalDate): Int = LocalDate(date.year, date.month, 1).plus(1, DateTimeUnit.MONTH).epochDay - 1

private fun lastDayOfYear(year: Int): Int = LocalDate(year, 12, 31).epochDay
