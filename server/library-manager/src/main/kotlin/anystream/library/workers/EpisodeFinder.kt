/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.library.workers

import anystream.media.file.ParsedFileNameResult.Tv.EpisodeFile
import anystream.models.Metadata
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs

/** @property isCertain False when the name of the file could mean other episodes too. */
internal data class FoundEpisodes(
    val episodes: List<Metadata>,
    val isCertain: Boolean,
)

/** Finds what a [file] contains among the episodes of its show, null when its first episode is missing. */
internal fun List<Metadata>.findEpisodes(file: EpisodeFile): FoundEpisodes? {
    val regular = filter { (it.parentIndex ?: 0) > 0 && it.index != null }.sortedWith(compareBy(Metadata::parentIndex, Metadata::index))
    file.airDate?.let { return regular.findAired(it) }

    val number = file.episodeNumber ?: file.absoluteNumber ?: return null
    val count = (file.lastEpisodeNumber ?: number) - number + 1
    val onlySeason = regular.mapNotNull(Metadata::parentIndex).distinct().singleOrNull()
    val season = file.seasonNumber ?: onlySeason
    if (season != null) {
        val found = filter { it.parentIndex == season && it.index in number..<number + count }.sortedBy(Metadata::index)
        if (found.firstOrNull()?.index == number) {
            // Special episodes have other numbers elsewhere.
            return FoundEpisodes(found, isCertain = found.size == count && (file.episodeNumber != null || season > 0))
        }
        // The numbers of a season can go on from the one before.
        if (file.episodeNumber != null || season == 0 || onlySeason != null) return null
    }
    val found = regular.drop((number - 1).coerceAtLeast(0)).take(count)
    // Otherwise the episode of this season just isn't known yet.
    if (season != null && found.any { it.parentIndex != season }) return null
    return if (number == 0 || found.isEmpty()) null else FoundEpisodes(found, isCertain = false)
}

private fun List<Metadata>.findAired(date: LocalDate): FoundEpisodes? {
    val day = date.toEpochDays()
    val days = mapNotNull { episode ->
        val airedAt = episode.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.date ?: return@mapNotNull null
        episode to airedAt.toEpochDays()
    }
    val aired = days.filter { (_, airedOn) -> airedOn == day }
    if (aired.isNotEmpty()) return FoundEpisodes(listOf(aired.first().first), isCertain = aired.size == 1)
    // Other time zones have other dates. The newest episode isn't the one of a file from the day after it,
    // whose own episode just isn't known yet.
    if (days.none { (_, airedOn) -> airedOn > day }) return null
    return days
        .singleOrNull { (_, airedOn) -> abs(airedOn - day) == 1L }
        ?.let { (episode) -> FoundEpisodes(listOf(episode), isCertain = false) }
}
