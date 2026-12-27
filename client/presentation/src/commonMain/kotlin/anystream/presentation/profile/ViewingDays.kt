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
package anystream.presentation.profile

import anystream.models.api.MINUTES_PER_DAY
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.minutesLabel
import anystream.models.api.timeOfDayLabel

/** In the order of [ViewingLimits.days]. */
val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")

private val MAX_MINUTES = listOf(0, 15, 30, 45, 60, 75, 90, 105, 120, 150, 180, 240, 300)

private const val HOUR_STEP = 30

/** What can be chosen as [ViewingDay.maxMinutes]. */
val ViewingDay.maxMinutesOptions: List<Pair<Int?, String>>
    get() = listOf<Pair<Int?, String>>(null to "No limit") +
        (MAX_MINUTES + listOfNotNull(maxMinutes)).distinct().sorted().map { it to if (it == 0) "None" else minutesLabel(it) }

val ViewingDay.fromOptions: List<Pair<Int, String>> get() = timeOptions(0..<MINUTES_PER_DAY, fromMinute)

val ViewingDay.untilOptions: List<Pair<Int, String>> get() = timeOptions(fromMinute + 1..MINUTES_PER_DAY, untilMinute)

private fun timeOptions(
    range: IntRange,
    selected: Int,
): List<Pair<Int, String>> =
    ((0..MINUTES_PER_DAY step HOUR_STEP).filter { it in range } + selected).distinct().sorted().map { it to timeOfDayLabel(it) }
