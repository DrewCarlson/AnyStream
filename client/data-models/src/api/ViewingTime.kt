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
package anystream.models.api

import kotlinx.serialization.Serializable

const val MINUTES_PER_DAY = 24 * 60

/** How much can be added for today at once. */
val EXTRA_VIEWING_MINUTES = listOf(15, 30)

/** When a profile may watch movies and episodes on one day of the week. */
@Serializable
data class ViewingDay(
    /** Null for no limit. */
    val maxMinutes: Int? = null,
    /** Minutes after midnight. */
    val fromMinute: Int = 0,
    val untilMinute: Int = MINUTES_PER_DAY,
) {
    val hasHours: Boolean get() = fromMinute > 0 || untilMinute < MINUTES_PER_DAY

    val isValid: Boolean
        get() = (maxMinutes == null || maxMinutes in 0..MINUTES_PER_DAY) && fromMinute in 0..<untilMinute && untilMinute <= MINUTES_PER_DAY

    /** Like "1 h 30 min, 8:00 to 20:00". */
    val label: String
        get() = listOfNotNull(
            maxMinutes?.let(::minutesLabel),
            if (hasHours) "${timeOfDayLabel(fromMinute)} to ${timeOfDayLabel(untilMinute)}" else null,
        ).joinToString().ifEmpty { "No limit" }
}

@Serializable
data class ViewingLimits(
    /** From Monday to Sunday. */
    val days: List<ViewingDay> = List(7) { ViewingDay() },
    /** Where the household lives, null for the time zone of the server. */
    val timeZone: String? = null,
) {
    val isValid: Boolean get() = days.size == 7 && days.all(ViewingDay::isValid)
}

/** The limits of a profile and how it is today, only for the user who manages it. */
@Serializable
data class ViewingTime(
    val limits: ViewingLimits,
    /** Used for the days and hours. */
    val timeZone: String,
    val watchedMinutes: Int,
    /** How long the profile can go on watching today, null for no limit. */
    val minutesLeft: Int? = null,
) {
    val label: String
        get() {
            val watched = if (watchedMinutes == 0) "Nothing watched today" else "${minutesLabel(watchedMinutes)} watched today"
            return when (minutesLeft) {
                null -> "$watched, no limit right now"
                0 -> "$watched, can't watch right now"
                else -> "$watched, ${minutesLabel(minutesLeft)} left"
            }
        }
}

@Serializable
class ExtraViewingTimeBody(
    /** One of [EXTRA_VIEWING_MINUTES]. */
    val minutes: Int,
)

/** Like "45 min" or "1 h 30 min". */
fun minutesLabel(minutes: Int): String {
    val hours = "${minutes / 60} h"
    return when {
        minutes < 60 -> "$minutes min"
        minutes % 60 == 0 -> hours
        else -> "$hours ${minutes % 60} min"
    }
}

/** Like "8:00", and "24:00" for the end of a day. */
fun timeOfDayLabel(minute: Int): String = "${minute / 60}:${(minute % 60).toString().padStart(2, '0')}"
