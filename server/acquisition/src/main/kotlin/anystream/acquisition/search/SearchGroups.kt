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
package anystream.acquisition.search

import anystream.acquisition.importing.ImportEpisode
import anystream.acquisition.importing.ImportTitle
import anystream.acquisition.wanted.NEW_FOR
import anystream.models.MetadataId
import anystream.models.ReleaseNumbering
import anystream.models.WantedItemRow
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/** As many episodes of a season are searched one by one, if that isn't half of it. */
private const val MAX_SINGLE_EPISODES = 3

/** Of a show, so that one with many episodes leaves room for others. */
private const val MAX_SINGLE_SEARCHES = 10
private val SEARCH_TIME = 24.hours

private const val DAILY_EPISODES_IN_YEAR = 100
private const val DAILY_EPISODES = 20

/** In which a show with four episodes a week has [DAILY_EPISODES]. */
private const val DAILY_EPISODES_DAYS = 35

/** Divides the episodes of a show that are due into searches. */
internal object SearchGroups {
    /**
     * @param rows of all episodes in one version.
     * @param due those whose search is due. Either all of them were requested by a person, or none.
     * @param singleSeasons in which only single episodes are searched, because packs have failed there.
     * @return the episodes of each search, the most urgent first.
     */
    fun plan(
        rows: List<WantedItemRow>,
        due: Set<MetadataId>,
        title: ImportTitle,
        numbering: ReleaseNumbering?,
        singleSeasons: Set<Int>,
        now: Instant,
    ): List<Set<MetadataId>> {
        val dueRows = rows.filter { it.metadataId in due }
        if (dueRows.isEmpty()) return emptyList()
        val isDaily = numbering == ReleaseNumbering.DAILY || (numbering == null && title.isDaily)
        val dueById = dueRows.associateBy { it.metadataId }
        val seasons = title.episodes
            .filter { it.season > 0 && it.season !in singleSeasons }
            .groupBy { it.season }
            .toSortedMap()
            .values
            .mapNotNull { episodes ->
                // The last search for the whole season has found nothing, so it's the turn of each episode.
                val searched = episodes.filter { episode -> dueById[episode.id]?.let { it.lastResult?.isSeason != true } == true }
                val isEnough = searched.size > MAX_SINGLE_EPISODES || searched.size * 2 >= episodes.size
                val isOver = if (isDaily) episodes.isYearOver(now) else episodes.haveAllAired(now)
                searched.map { it.id }.toSet().takeIf { it.isNotEmpty() && isEnough && isOver }
            }
        val inSeasons = seasons.flatten().toSet()
        val singles = dueRows
            .filter { it.metadataId !in inSeasons }
            .sortedByDescending { it.availableAt ?: Instant.DISTANT_PAST }
        val allowed = if (dueRows.all { it.searchRequestedAt != null }) singles else singles.take(countFreeSearches(rows, now))
        val (new, old) = allowed.partition { row -> row.availableAt?.let { now - it <= NEW_FOR } == true }
        return new.map { setOf(it.metadataId) } + seasons + old.map { setOf(it.metadataId) }
    }

    /** All episodes of one search have the same time. */
    private fun countFreeSearches(
        rows: List<WantedItemRow>,
        now: Instant,
    ): Int {
        val searches = rows.mapNotNull { it.lastSearchAt }.filter { it <= now && now - it < SEARCH_TIME }.distinct()
        return (MAX_SINGLE_SEARCHES - searches.size).coerceAtLeast(0)
    }

    private fun List<ImportEpisode>.haveAllAired(now: Instant): Boolean {
        val lastAired = filter { episode -> episode.airsAt?.let { now - it > NEW_FOR } == true }.maxOfOrNull { it.number } ?: 0
        // One without a date has aired as well when a later one has for long.
        return all { episode -> episode.airsAt?.let { it <= now } ?: (episode.number < lastAired) }
    }

    /** Seasons of daily shows mostly are years, and there are no packs before. */
    private fun List<ImportEpisode>.isYearOver(now: Instant): Boolean {
        val last = mapNotNull { it.airDate }.maxOrNull() ?: return false
        return haveAllAired(now) && last.year < now.toLocalDateTime(TimeZone.UTC).year
    }
}

private val ImportEpisode.airsAt: Instant? get() = airDate?.atStartOfDayIn(TimeZone.UTC)

/** Whether it seems to have a new episode almost every day. Several on the same day are only a season that came at once. */
internal val ImportTitle.isDaily: Boolean
    get() {
        val dates: List<LocalDate> = episodes
            .filter { it.season > 0 }
            .mapNotNull { it.airDate }
            .distinct()
            .sorted()
        if (dates
                .groupingBy { it.year }
                .eachCount()
                .values
                .any { it > DAILY_EPISODES_IN_YEAR }
        ) {
            return true
        }
        val last = dates.takeLast(DAILY_EPISODES)
        return last.size == DAILY_EPISODES && last.first().daysUntil(last.last()) <= DAILY_EPISODES_DAYS
    }
