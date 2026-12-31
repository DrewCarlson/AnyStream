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
package anystream.acquisition.importing

import anystream.acquisition.decision.UsualRuntimes
import anystream.acquisition.decision.firstRuntimeOf
import anystream.acquisition.release.EpisodeNumbers
import anystream.models.AcquisitionRow
import anystream.models.MediaKind
import anystream.models.MetadataId
import kotlinx.datetime.LocalDate
import kotlin.time.Duration

/** Loads what checks, file names and imports have to know about a movie or show. */
fun interface TitleLoader {
    /** @param id of the movie or show. Null when it's gone or something else. */
    suspend fun load(id: MetadataId): ImportTitle?

    /** With the order of the episodes that the download was chosen with. */
    suspend fun load(acquisition: AcquisitionRow): ImportTitle? {
        val title = acquisition.metadataId?.let { load(it) } ?: return null
        return acquisition.episodeOrder?.let(title::withConfirmedOrder) ?: title
    }
}

class ImportTitle(
    val id: MetadataId,
    val kind: MediaKind,
    val title: String,
    val originalTitle: String? = null,
    val year: Int? = null,
    val collection: String? = null,
    val certification: String? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    /** Of a movie, or the usual one of an episode. */
    val runtime: Duration? = null,
    /** In the order and with the numbers in which the files of the show are named, which can differ from what is shown. */
    val episodes: List<ImportEpisode> = emptyList(),
    /** For names of releases, in all known orders of the show. Null for movies. */
    val numbers: EpisodeNumbers? = null,
    val tvdbId: Int? = null,
) {
    private val episodesById = episodes.associateBy { it.id }

    fun findEpisode(id: MetadataId): ImportEpisode? = episodesById[id]

    /** Of a file with all of these movies or episodes, null when it isn't known for one of them. */
    internal fun findRuntime(ids: Collection<MetadataId>): Duration? =
        UsualRuntimes(ids.associateWith { firstRuntimeOf(listOf(findEpisode(it)?.runtime, runtime)) }).find(ids)

    internal fun withConfirmedOrder(id: String): ImportTitle =
        ImportTitle(
            id = this.id,
            kind = kind,
            title = title,
            originalTitle = originalTitle,
            year = year,
            collection = collection,
            certification = certification,
            imdbId = imdbId,
            tmdbId = tmdbId,
            runtime = runtime,
            episodes = episodes,
            numbers = numbers?.withConfirmedOrder(id),
            tvdbId = tvdbId,
        )
}

class ImportEpisode(
    val id: MetadataId,
    /** 0 for specials. */
    val season: Int,
    val number: Int,
    val absolute: Int? = null,
    val airDate: LocalDate? = null,
    val title: String? = null,
    val seasonTitle: String? = null,
    val runtime: Duration? = null,
)
