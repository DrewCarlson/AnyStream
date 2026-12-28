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
import anystream.acquisition.release.TITLE_COUNTRIES
import anystream.acquisition.release.titleKeys
import anystream.db.MetadataDao
import anystream.db.TitleSearchDao
import anystream.models.MediaType
import anystream.models.MetadataId

private const val TITLES_AT_ONCE = 500

/** A movie or show with everything that a release can call it. */
internal class IndexedTitle(
    val id: MetadataId,
    val names: Collection<String>,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val tvdbId: Int? = null,
    val isShow: Boolean = false,
)

/**
 * Finds the movies and shows that new releases can belong to, without looking at each of them. A release can still be of another one,
 * which [ReleaseJudge] decides.
 */
internal class WantedIndex(
    titles: Iterable<IndexedTitle>,
) {
    /** What belongs to one kind of title. Movies and shows can have the same name, and also the same number in some databases. */
    private class Index {
        val byName = HashMap<String, Set<MetadataId>>()
        val byImdbId = HashMap<Long, Set<MetadataId>>()
        val byTmdbId = HashMap<Int, Set<MetadataId>>()
        val byTvdbId = HashMap<Int, Set<MetadataId>>()
    }

    private val movies = Index()
    private val shows = Index()

    init {
        for (title in titles) {
            val index = if (title.isShow) shows else movies
            title.names
                .flatMap(::titleKeys)
                .toSet()
                .forEach { index.byName.add(it, title.id) }
            title.imdbId?.toImdbNumber()?.let { index.byImdbId.add(it, title.id) }
            title.tmdbId?.let { index.byTmdbId.add(it, title.id) }
            title.tvdbId?.let { index.byTvdbId.add(it, title.id) }
        }
    }

    // Almost all of them have one, and a small set takes less memory than one that can grow.
    private fun <K> HashMap<K, Set<MetadataId>>.add(
        key: K,
        id: MetadataId,
    ) = merge(key, setOf(id)) { present, added -> present + added }

    /**
     * @param name null when it wasn't understood.
     * @param isShow in which part of the site it was found, null when that has both.
     */
    fun find(
        match: ReleaseMatch,
        name: ReleaseName?,
        isShow: Boolean? = null,
    ): Set<MetadataId> =
        buildSet {
            if (isShow != true) addAll(movies.find(match, name))
            if (isShow != false) addAll(shows.find(match, name))
        }

    private fun Index.find(
        match: ReleaseMatch,
        name: ReleaseName?,
    ): Set<MetadataId> {
        val titles = name?.titles.orEmpty()
        // The year can be a part of the title, like in "Winter 1984".
        val withYear = name?.year?.let { year -> titles.map { "$it $year" } }.orEmpty()
        // A country tells shows with the same name apart, and then it isn't a part of it.
        val withoutCountry = if (this === shows) {
            titles.filter { it.substringAfterLast(' ') in TITLE_COUNTRIES }.map { it.substringBeforeLast(' ') }
        } else {
            emptyList()
        }
        return buildSet {
            for (title in titles + withYear + withoutCountry) for (key in titleKeys(title)) addAll(byName[key].orEmpty())
            match.imdbId?.toImdbNumber()?.let { addAll(byImdbId[it].orEmpty()) }
            match.tmdbId?.let { addAll(byTmdbId[it].orEmpty()) }
            match.tvdbId?.let { addAll(byTvdbId[it].orEmpty()) }
        }
    }

    private fun String.toImdbNumber(): Long? = removePrefix("tt").toLongOrNull()?.takeIf { it > 0 }

    companion object {
        suspend fun load(
            ids: Set<MetadataId>,
            metadataDao: MetadataDao,
            searchDao: TitleSearchDao,
        ): WantedIndex {
            val aliases = listOf(MediaType.MOVIE, MediaType.TV_SHOW)
                .flatMap { searchDao.findAllAliases(it) }
                .filter { it.metadataId in ids }
                .groupBy({ it.metadataId }, { it.title })
            // A person can have changed the title, but releases have the one of the provider.
            val titles = ids.chunked(TITLES_AT_ONCE).flatMap { part ->
                val present = metadataDao.findAllByIds(part)
                val infos = searchDao.findInfos(part).associateBy { it.metadataId }
                present.zip(metadataDao.findAsProvided(present)) { title, provided ->
                    IndexedTitle(
                        id = title.id,
                        names = setOfNotNull(title.title, provided.title, title.originalTitle) + aliases[title.id].orEmpty(),
                        imdbId = title.imdbId ?: infos[title.id]?.imdbId,
                        tmdbId = title.tmdbId,
                        tvdbId = infos[title.id]?.tvdbId,
                        isShow = title.mediaType == MediaType.TV_SHOW,
                    )
                }
            }
            return WantedIndex(titles)
        }
    }
}
