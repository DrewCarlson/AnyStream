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
package anystream.presentation.calendar

import anystream.models.api.CalendarEntry
import anystream.models.api.CalendarKind
import anystream.models.api.UpcomingEpisode
import kotlinx.datetime.LocalDate

/** By the day they air. Episodes of a season that air on the same day are one item, as in the calendar. */
fun List<UpcomingEpisode>.toCalendarDays(today: LocalDate): List<CalendarDay> =
    map { episode ->
        CalendarEntry(
            metadataId = episode.metadataId,
            kind = CalendarKind.EPISODE,
            title = episode.title,
            showId = episode.showId,
            showTitle = episode.showTitle,
            season = episode.season,
            episode = episode.episode,
            date = episode.airDate,
            isSeasonStart = episode.isSeasonStart,
            isSeasonEnd = episode.isSeasonEnd,
        )
    }.toItems(today)
        .groupBy { it.date }
        .map { (date, items) -> CalendarDay(date, date.toCalendarDay(today), items) }
