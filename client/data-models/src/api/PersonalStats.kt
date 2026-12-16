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
package anystream.models.api

import anystream.models.MetadataId
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlin.time.Duration

/** What the user played in a period, from what is still in the history. Everything counts for the day on which it was started. */
@Serializable
data class PersonalStats(
    val watched: Duration = Duration.ZERO,
    /** Different movies that were finished. */
    val movies: Int = 0,
    /** Different episodes that were finished. */
    val episodes: Int = 0,
    /** Of which something was played. */
    val shows: Int = 0,
    /** Only those in which something was played, the oldest is first. */
    val months: List<MonthStats> = emptyList(),
    /** Seven, from Monday on. */
    val weekdays: List<Duration> = emptyList(),
    /** One for each hour of the day. */
    val hours: List<Duration> = emptyList(),
    val topShows: List<TitleStats> = emptyList(),
    val topMovies: List<TitleStats> = emptyList(),
    /** A title counts for each of its genres. */
    val topGenres: List<GenreStats> = emptyList(),
    val longestDay: DayStats? = null,
    /** How many days in a row something was played. */
    val longestStreak: Int = 0,
    val first: HistoryEntry? = null,
    val last: HistoryEntry? = null,
    /** All that have something in them, also outside of the period. The newest is first. */
    val years: List<Int> = emptyList(),
)

@Serializable
data class MonthStats(
    val year: Int,
    /** From 1 to 12. */
    val month: Int,
    val watched: Duration,
)

@Serializable
data class DayStats(
    val date: LocalDate,
    val watched: Duration,
)

@Serializable
data class TitleStats(
    val title: String,
    /** Null when the library doesn't have the title anymore. */
    val metadataId: MetadataId? = null,
    val watched: Duration,
)

@Serializable
data class GenreStats(
    val name: String,
    val watched: Duration,
)
