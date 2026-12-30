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
package anystream.presentation.newepisodes

import anystream.presentation.history.toDayLabel
import kotlinx.datetime.LocalDate

/** Like "Next episode tomorrow", null when it aired before [today]. */
internal fun LocalDate.toNextEpisodeLabel(today: LocalDate): String? {
    if (this < today) return null
    return "Next episode ${toUpcomingDay(today)}"
}

/** Like "tomorrow" or "on Jan 5, 2027". */
internal fun LocalDate.toUpcomingDay(today: LocalDate): String {
    val day = toDayLabel(today)
    return if (day == "Today" || day == "Tomorrow") day.lowercase() else "on $day"
}
