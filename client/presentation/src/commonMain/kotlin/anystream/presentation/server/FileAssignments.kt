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
package anystream.presentation.server

import anystream.models.AcquisitionFileKind
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionReason
import anystream.models.MetadataId
import anystream.models.api.AcquisitionEpisode
import anystream.models.api.AcquisitionFile
import anystream.models.api.FileAssignment

/** What the files of a download are, as chosen by a person. */
class FileAssignments private constructor(
    /** Those that can be assigned, in the order of their names. */
    val files: List<AcquisitionFile>,
    /** In the order of the show, empty for a movie. */
    val episodes: List<AcquisitionEpisode>,
    private val movieId: MetadataId?,
    private val chosen: Map<Int, List<MetadataId>>,
) {
    constructor(
        files: List<AcquisitionFile>,
        episodes: List<AcquisitionEpisode>,
        movieId: MetadataId?,
    ) : this(
        files = files
            .filter { it.canAssign && it.kind == AcquisitionFileKind.VIDEO }
            .sortedWith { a, b -> compareNames(a.path, b.path) },
        episodes = episodes.sortedWith(compareBy({ it.season == 0 }, { it.season }, { it.number })),
        movieId = movieId.takeIf { episodes.isEmpty() },
        // The other file with the same is the one that is used.
        chosen = files.associate { it.index to it.metadataIds.takeIf { _ -> it.problem != AcquisitionReason.DUPLICATE }.orEmpty() },
    )

    private val byId = episodes.associateBy { it.metadataId }

    /** The file of the movie. */
    val movieFile: Int? get() = files.firstOrNull { movieId != null && movieId in idsOf(it.index) }?.index

    /** The present ones stay with a file that can't be changed anymore, so an episode is only free without them. */
    private val fixed = chosen.filterKeys { index -> files.none { it.index == index } }.values.flatten()

    /** Episodes that several files claim to be. */
    val duplicates: List<AcquisitionEpisode>
        get() = (files.flatMap { idsOf(it.index).distinct() } + fixed)
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
            .mapNotNull(byId::get)

    val canSave: Boolean get() = duplicates.isEmpty() && files.any { idsOf(it.index).isNotEmpty() }

    /** Whether [fill] would do something. */
    val canFill: Boolean get() = fill().chosen != chosen

    /** Whether any file has an episode yet. */
    val isStarted: Boolean get() = files.any { idsOf(it.index).isNotEmpty() }

    fun idsOf(index: Int): List<MetadataId> = chosen[index].orEmpty()

    fun episodesOf(index: Int): List<AcquisitionEpisode> = idsOf(index).mapNotNull(byId::get)

    /** @param ids empty to leave the file out. */
    fun with(
        index: Int,
        ids: List<MetadataId>,
    ): FileAssignments = copy(chosen + (index to ids.distinct()))

    /** Only one file is the movie. */
    fun withMovieFile(index: Int): FileAssignments {
        val id = movieId ?: return this
        return copy(chosen + files.associate { it.index to if (it.index == index) listOf(id) else emptyList() })
    }

    /** The episode after the last one of the file, for files with several of them. */
    fun nextEpisodeOf(index: Int): AcquisitionEpisode? {
        val last = idsOf(index).lastOrNull() ?: return null
        return episodeAfter(last)
    }

    /**
     * Gives the files that aren't assigned the episodes after those of the file before them. Starts with the first
     * episode that the download is for, and leaves the rest alone at the end of a season.
     */
    fun fill(): FileAssignments {
        if (episodes.isEmpty()) return this
        val result = chosen.toMutableMap()
        val used = (fixed + files.flatMap { idsOf(it.index) }).toMutableSet()
        var previous: MetadataId? = null
        files.forEach { file ->
            val present = idsOf(file.index)
            if (present.isNotEmpty()) {
                previous = present.last()
                return@forEach
            }
            // Those stay out unless somebody chooses them.
            if (file.problem in UNNEEDED) return@forEach
            val before = previous
            val next = if (before == null) {
                episodes.firstOrNull { it.state == AcquisitionItemState.WANTED } ?: episodes.first()
            } else {
                episodeAfter(before)
            }
            if (next == null || !used.add(next.metadataId)) return@forEach
            result[file.index] = listOf(next.metadataId)
            previous = next.metadataId
        }
        return copy(result)
    }

    /** All that is shown, since saving also confirms what the server found out itself. */
    fun toList(): List<FileAssignment> = files.map { FileAssignment(it.index, idsOf(it.index)) }

    private fun episodeAfter(id: MetadataId): AcquisitionEpisode? {
        val index = episodes.indexOfFirst { it.metadataId == id }
        val next = episodes.getOrNull(index + 1) ?: return null
        return next.takeIf { index >= 0 && it.season == episodes[index].season }
    }

    private fun copy(chosen: Map<Int, List<MetadataId>>) = FileAssignments(files, episodes, movieId, chosen)
}

private val UNNEEDED = setOf(AcquisitionReason.SAMPLE, AcquisitionReason.EXTRA, AcquisitionReason.DUPLICATE)
private val NUMBER_OR_TEXT = Regex("[0-9]+|[^0-9]+")

/** So that "Part 10" comes after "Part 2". */
internal fun compareNames(
    a: String,
    b: String,
): Int {
    val left = NUMBER_OR_TEXT.findAll(a.lowercase()).map { it.value }.toList()
    val right = NUMBER_OR_TEXT.findAll(b.lowercase()).map { it.value }.toList()
    left.zip(right).forEach { (first, second) ->
        val result = if (first[0].isNumber && second[0].isNumber) {
            val firstDigits = first.trimStart('0')
            val secondDigits = second.trimStart('0')
            compareValuesBy(firstDigits, secondDigits, { it.length }, { it })
        } else {
            first.compareTo(second)
        }
        if (result != 0) return result
    }
    return left.size.compareTo(right.size)
}

private val Char.isNumber: Boolean get() = this in '0'..'9'
