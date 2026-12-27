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
package anystream.acquisition.provider

private val SHOW_CATEGORIES = setOf(ReleaseCategory.SHOWS, ReleaseCategory.ANIME)
private val IMDB_ID = Regex("tt\\d+")

/** Whether the site has to be asked at all. Otherwise nothing can be found there. */
internal fun ReleaseProviderAbilities.canSearch(query: ReleaseQuery): Boolean =
    when {
        query.category == null && !hasAllCategories -> false
        query.category != null && query.category !in categories -> false
        query.page > 1 && !hasPages -> false
        query.hasEpisode && categories.none(SHOW_CATEGORIES::contains) -> false
        else -> canSearchText(query) || canSearchImdbId(query) || canSearchTmdbId(query) || canSearchTvdbId(query)
    }

internal fun ReleaseProviderAbilities.canSearchText(query: ReleaseQuery): Boolean = hasTextSearch && !query.text.isNullOrBlank()

internal fun ReleaseProviderAbilities.canSearchImdbId(query: ReleaseQuery): Boolean {
    val isShow = query.hasEpisode || query.category in SHOW_CATEGORIES
    return findsImdbIds && query.imdbId?.let(IMDB_ID::matches) == true && !(isShow && showsNeedTvdbIds)
}

internal fun ReleaseProviderAbilities.canSearchTmdbId(query: ReleaseQuery): Boolean = findsTmdbIds && query.tmdbId != null

internal fun ReleaseProviderAbilities.canSearchTvdbId(query: ReleaseQuery): Boolean =
    findsTvdbIds && query.tvdbId != null && (query.category == null || query.category in SHOW_CATEGORIES)

private val ReleaseQuery.hasEpisode: Boolean get() = season != null || airDate != null || absoluteEpisode != null
