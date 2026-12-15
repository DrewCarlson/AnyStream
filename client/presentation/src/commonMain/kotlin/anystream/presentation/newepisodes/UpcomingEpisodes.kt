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

import anystream.models.api.UpcomingEpisode
import anystream.presentation.history.toDayLabel
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Like "S1 · E1 · Pilot · First of the season". */
val UpcomingEpisode.details: String
    get() = listOfNotNull(
        season?.let { "S$it" },
        episode?.let { "E$it" },
        title.ifEmpty { null },
        when {
            isSeasonStart -> "First of the season"
            isSeasonEnd -> "Last of the season"
            else -> null
        },
    ).joinToString(" · ")

/** By the day they air, like "Tomorrow" or "Jan 5, 2024". What today is depends on the [zone]. */
fun List<UpcomingEpisode>.groupByAirDate(
    now: Instant,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): Map<String, List<UpcomingEpisode>> {
    val today = now.toLocalDateTime(zone).date
    return groupBy { it.airDate.toDayLabel(today) }
}

/** Like "Next episode tomorrow", null when it aired before [today]. */
internal fun LocalDate.toNextEpisodeLabel(today: LocalDate): String? {
    if (this < today) return null
    val day = toDayLabel(today)
    return "Next episode ${if (day == "Today" || day == "Tomorrow") day.lowercase() else "on $day"}"
}
