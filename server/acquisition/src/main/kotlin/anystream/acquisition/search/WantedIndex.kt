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

import anystream.acquisition.provider.ReleaseMatch
import anystream.acquisition.release.ReleaseName
import anystream.acquisition.release.titleKeys
import anystream.db.MetadataDao
import anystream.db.TitleSearchDao
import anystream.models.MediaType
import anystream.models.MetadataId

private const val TITLES_AT_ONCE = 500

/** A movie with everything that a release can call it. */
internal class IndexedMovie(
    val id: MetadataId,
    val names: Collection<String>,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
)

/**
 * Finds the movies that new releases can belong to, without looking at each of them. A release can still be of another one,
 * which [ReleaseJudge] decides.
 */
internal class WantedIndex(
    movies: Iterable<IndexedMovie>,
) {
    private val byName = HashMap<String, Set<MetadataId>>()
    private val byImdbId = HashMap<Long, Set<MetadataId>>()
    private val byTmdbId = HashMap<Int, Set<MetadataId>>()

    init {
        for (movie in movies) {
            movie.names
                .flatMap(::titleKeys)
                .toSet()
                .forEach { byName.add(it, movie.id) }
            movie.imdbId?.toImdbNumber()?.let { byImdbId.add(it, movie.id) }
            movie.tmdbId?.let { byTmdbId.add(it, movie.id) }
        }
    }

    // Almost all of them have one, and a small set takes less memory than one that can grow.
    private fun <K> HashMap<K, Set<MetadataId>>.add(
        key: K,
        id: MetadataId,
    ) = merge(key, setOf(id)) { present, added -> present + added }

    /** @param name null when it wasn't understood. */
    fun find(
        match: ReleaseMatch,
        name: ReleaseName?,
    ): Set<MetadataId> {
        val titles = name?.titles.orEmpty()
        // The year can be a part of the title, like in "Winter 1984".
        val withYear = name?.year?.let { year -> titles.map { "$it $year" } }.orEmpty()
        return buildSet {
            for (title in titles + withYear) for (key in titleKeys(title)) addAll(byName[key].orEmpty())
            match.imdbId?.toImdbNumber()?.let { addAll(byImdbId[it].orEmpty()) }
            match.tmdbId?.let { addAll(byTmdbId[it].orEmpty()) }
        }
    }

    private fun String.toImdbNumber(): Long? = removePrefix("tt").toLongOrNull()?.takeIf { it > 0 }

    companion object {
        suspend fun load(
            ids: Set<MetadataId>,
            metadataDao: MetadataDao,
            searchDao: TitleSearchDao,
        ): WantedIndex {
            val aliases = searchDao
                .findAllAliases(MediaType.MOVIE)
                .filter { it.metadataId in ids }
                .groupBy({ it.metadataId }, { it.title })
            // A person can have changed the title, but releases have the one of the provider.
            val movies = ids.chunked(TITLES_AT_ONCE).flatMap { part ->
                val present = metadataDao.findAllByIds(part)
                present.zip(metadataDao.findAsProvided(present)) { movie, provided ->
                    IndexedMovie(
                        id = movie.id,
                        names = setOfNotNull(movie.title, provided.title, movie.originalTitle) + aliases[movie.id].orEmpty(),
                        imdbId = movie.imdbId,
                        tmdbId = movie.tmdbId,
                    )
                }
            }
            return WantedIndex(movies)
        }
    }
}
