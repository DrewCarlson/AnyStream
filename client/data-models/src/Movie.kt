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
package anystream.models

import dev.drewhamilton.poko.Poko
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Instant

@Poko
@Serializable
class Movie(
    val id: MetadataId,
    val title: String,
    val overview: String,
    val tagline: String? = null,
    val tmdbId: Int,
    val imdbId: String?,
    val runtime: Duration,
    val releaseDate: Instant?,
    val createdAt: Instant,
    val tmdbRating: Int? = null,
    val contentRating: String?,
    /**
     * Canonical provider-scoped id (e.g. `wire:movie:77`). Null for rows
     * created without a provider association. Used by API surfaces that
     * accept either the public [id] or the [remoteId] form for lookup.
     */
    val remoteId: String? = null,
) {
    val releaseYear: String?
        get() = releaseDate
            ?.toLocalDateTime(TimeZoneContext.System.currentTimeZone())
            ?.year
            ?.toString()
}

@Poko
@Serializable
class Image(
    val filePath: String,
    val language: String,
)

fun Metadata.toMovieModel(): Movie {
    check(mediaType == MediaType.MOVIE) {
        "MetadataDb item '$id' is of type '$mediaType', cannot convert to Movie model."
    }
    return Movie(
        id = id,
        remoteId = remoteId,
        title = checkNotNull(title),
        overview = overview.orEmpty(),
        tmdbId = tmdbId ?: -1,
        imdbId = imdbId,
        runtime = checkNotNull(runtime),
        releaseDate = firstAvailableAt,
        createdAt = createdAt,
        tagline = null, // tagline,
        tmdbRating = tmdbRating,
        contentRating = contentRating,
    )
}
