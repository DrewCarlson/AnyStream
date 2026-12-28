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
import kotlinx.serialization.Serializable
import kotlin.time.Instant

@Poko
@Serializable
class TvSeason(
    val id: MetadataId,
    val name: String,
    val overview: String,
    val seasonNumber: Int,
    val airDate: Instant?,
    val tmdbId: Int?,
    val remoteId: String? = null,
    /** Also those that haven't aired. Only known on the page of a show. */
    val episodeCount: Int? = null,
)

fun Metadata.toTvSeasonModel(episodeCount: Int? = null): TvSeason {
    check(mediaType == MediaType.TV_SEASON) {
        "MetadataDb item '$id' is of type '$mediaType', cannot convert to TvSeason model."
    }
    return TvSeason(
        id = id,
        remoteId = remoteId,
        name = checkNotNull(title),
        overview = overview.orEmpty(),
        seasonNumber = checkNotNull(index),
        airDate = firstAvailableAt,
        tmdbId = tmdbId,
        episodeCount = episodeCount,
    )
}
