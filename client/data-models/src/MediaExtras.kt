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
package anystream.models

import kotlinx.serialization.Serializable

/** How a site rates a title. */
@Serializable
data class Rating(
    /** Lowercase, like "imdb", "tmdb", "metacritic" or "rottentomatoes". */
    val source: String,
    /** In the scale of the site, like 7.8 or 94. */
    val value: Double,
    val votes: Int? = null,
)

/** Movies that belong together, only with those in the library. */
@Serializable
data class MovieCollection(
    val id: CollectionId,
    val name: String,
    val movies: List<Movie> = emptyList(),
)

/** Titles in the library. */
@Serializable
data class RelatedTitles(
    val movies: List<Movie> = emptyList(),
    val tvShows: List<TvShow> = emptyList(),
) {
    val isEmpty: Boolean get() = movies.isEmpty() && tvShows.isEmpty()
}

@Serializable
enum class ShowStatus {
    CONTINUING,
    ENDED,
    UPCOMING,
}

@Serializable
data class TvNetwork(
    val name: String,
    val tmdbId: Int? = null,
    val originCountry: String? = null,
)

/** What the details of a movie or show contain next to the title itself. */
@Serializable
data class MediaExtras(
    val originalTitle: String? = null,
    val ratings: List<Rating> = emptyList(),
    /** The id of a YouTube video. */
    val trailerId: String? = null,
    val collection: MovieCollection? = null,
    val related: RelatedTitles = RelatedTitles(),
    /** Null for movies and when it isn't known. */
    val showStatus: ShowStatus? = null,
    val network: String? = null,
    /** The complete addresses at the metadata provider, only for titles that the server doesn't have. */
    val posterUrl: String? = null,
    val backdropUrl: String? = null,
    /** Only for titles that the server doesn't have, as their genres have no ids yet. */
    val genreNames: List<String> = emptyList(),
    val networks: List<TvNetwork> = emptyList(),
) {
    /** Older servers only send the first network. */
    val networkNames: List<String> get() = networks.map { it.name }.ifEmpty { listOfNotNull(network) }
}
