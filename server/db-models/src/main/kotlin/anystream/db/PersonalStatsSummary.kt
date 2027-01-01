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
package anystream.db

import anystream.models.MetadataId
import anystream.models.api.DayStats
import anystream.models.api.GenreStats
import anystream.models.api.HistoryEntry
import anystream.models.api.MonthStats
import anystream.models.api.PersonalStats
import anystream.models.api.TitleStats
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

private const val TOP_LIMIT = 5

/** An entry of the history, with the ids that it keeps when its title is gone. */
internal data class Play(
    val entry: HistoryEntry,
    val metadataId: MetadataId,
    /** Null for movies. */
    val showId: MetadataId? = null,
    val genres: List<String> = emptyList(),
)

/** @param plays the oldest is first. Not calculated by the database, which doesn't know when clocks change in [zone]. */
internal fun summarize(
    plays: List<Play>,
    zone: TimeZone,
    from: LocalDate? = null,
    to: LocalDate? = null,
): PersonalStats {
    val allDays = plays.groupBy {
        it.entry.startedAt
            .toLocalDateTime(zone)
            .date
    }
    val days = allDays.filterKeys { (from == null || it >= from) && (to == null || it <= to) }
    val current = days.values.flatten()
    val (movies, episodes) = current.partition { it.showId == null }
    val watchedByDay = days.mapValues { (_, dayPlays) -> dayPlays.watched() }
    return PersonalStats(
        watched = current.watched(),
        movies = movies.finished().size,
        episodes = episodes.countFinishedEpisodes(),
        shows = episodes.distinctBy { it.showId }.size,
        months = watchedByDay.entries
            .groupBy({ it.key.year to it.key.month.number }, { it.value })
            .map { (month, durations) -> MonthStats(month.first, month.second, durations.sum()) },
        weekdays = (1..7).map { weekday -> watchedByDay.filterKeys { it.dayOfWeek.ordinal + 1 == weekday }.values.sum() },
        hours = watchedByHour(current, zone),
        topShows = episodes.topTitles { it.showId },
        topMovies = movies.topTitles { it.metadataId },
        topGenres = current
            .flatMap { play -> play.genres.distinct().map { it to play.entry.watched } }
            .groupBy({ it.first }, { it.second })
            .map { (name, durations) -> GenreStats(name, durations.sum()) }
            .sortedByDescending { it.watched }
            .take(TOP_LIMIT),
        longestDay = watchedByDay.maxByOrNull { it.value }?.let { (date, watched) -> DayStats(date, watched) },
        longestStreak = longestStreak(days.keys),
        first = current.firstOrNull()?.entry,
        last = current.lastOrNull()?.entry,
        years = allDays.keys
            .map { it.year }
            .distinct()
            .sortedDescending(),
    )
}

private fun List<Play>.finished(): List<Play> = filter { it.entry.isComplete }.distinctBy { it.metadataId }

/** An episode counts once, also when it was seen in a file with several ones and in its own. */
private fun List<Play>.countFinishedEpisodes(): Int =
    buildSet<Any> {
        this@countFinishedEpisodes.filter { it.entry.isComplete }.forEach { play ->
            val first = play.entry.episode
            if (first == null) {
                add(play.metadataId)
            } else {
                (first..maxOf(first, play.entry.lastEpisode ?: first)).forEach { add(Triple(play.showId, play.entry.season, it)) }
            }
        }
    }.size

private fun List<Play>.topTitles(id: (Play) -> MetadataId?): List<TitleStats> =
    groupBy(id)
        .values
        .map { plays ->
            val newest = plays.last().entry
            TitleStats(
                title = newest.showTitle ?: newest.title,
                metadataId = plays.firstNotNullOfOrNull { it.entry.showId ?: it.entry.metadataId },
                watched = plays.watched(),
            )
        }.sortedByDescending { it.watched }
        .take(TOP_LIMIT)

/** As if nothing was paused, because nobody knows when that was. */
private fun watchedByHour(
    plays: List<Play>,
    zone: TimeZone,
): List<Duration> {
    val hours = MutableList(24) { Duration.ZERO }
    plays.forEach { play ->
        var time = play.entry.startedAt
        var left = play.entry.watched
        while (left > Duration.ZERO) {
            val local = time.toLocalDateTime(zone)
            val untilNextHour = 1.hours - local.minute.minutes - local.second.seconds - local.nanosecond.nanoseconds
            val part = minOf(left, untilNextHour)
            hours[local.hour] += part
            time += part
            left -= part
        }
    }
    return hours
}

private fun longestStreak(days: Collection<LocalDate>): Int {
    var longest = 0
    var current = 0
    var previous: LocalDate? = null
    days.sorted().forEach { day ->
        current = if (previous?.daysUntil(day) == 1) current + 1 else 1
        longest = maxOf(longest, current)
        previous = day
    }
    return longest
}

private fun List<Play>.watched(): Duration = map { it.entry.watched }.sum()

private fun Collection<Duration>.sum(): Duration = fold(Duration.ZERO, Duration::plus)
