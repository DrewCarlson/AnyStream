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
package anystream.metadata.providers.wire

import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.RemoteId
import wire.models.WireCoverType
import wire.models.WireCredits
import wire.models.WireImage
import wire.models.WireMovie
import wire.models.WireRating
import wire.models.WireTvEpisode
import wire.models.WireTvSeason
import wire.models.WireTvShow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

/**
 * Pure Wire model -> [ProviderRecord] conversions. No DB access, no I/O.
 */
internal object WireMappers {
    const val PROVIDER = "wire"

    fun WireMovie.toRecord(): ProviderRecord.Movie =
        ProviderRecord.Movie(
            remoteId = movieRemoteId(tmdbId),
            title = title,
            originalTitle = originalTitle,
            year = year,
            overview = overview,
            tagline = tagline,
            runtime = runtime,
            releaseDate = premiere ?: theatricalRelease ?: digitalRelease ?: physicalRelease,
            certification = certifications
                .firstOrNull { it.country == "US" }
                ?.certification
                ?: certifications.firstOrNull()?.certification,
            tmdbId = tmdbId,
            imdbId = imdbId,
            tmdbRating = ratings.tmdbRatingPercent(),
            genres = genres,
            companies = listOfNotNull(studio),
            credits = credits.toProviderCredits(),
            images = images.toMovieOrShowImages(),
        )

    fun WireTvShow.toRecord(): ProviderRecord.TvShow {
        val showId = showRemoteId(tmdbId)
        val nonZeroSeasons = seasons.filter { it.seasonNumber > 0 }
        return ProviderRecord.TvShow(
            remoteId = showId,
            title = title,
            overview = overview,
            firstAirDate = firstAirDate,
            certification = certifications
                .firstOrNull { it.country == "US" }
                ?.certification
                ?: certifications.firstOrNull()?.certification,
            tmdbId = tmdbId,
            tmdbRating = ratings.tmdbRatingPercent(),
            genres = genres,
            credits = credits.toProviderCredits(),
            images = images.toMovieOrShowImages(),
            seasons = nonZeroSeasons.map { it.toRecord(showId) },
        )
    }

    fun WireTvSeason.toRecord(showRemoteId: RemoteId): ProviderRecord.TvSeason {
        val showTmdbId = showRemoteId.id.toIntOrNull() ?: -1
        val seasonId = seasonRemoteId(showTmdbId, seasonNumber)
        return ProviderRecord.TvSeason(
            remoteId = seasonId,
            showRemoteId = showRemoteId,
            seasonNumber = seasonNumber,
            title = title ?: "Season $seasonNumber",
            overview = overview.orEmpty(),
            airDate = airDate,
            tmdbId = tmdbId,
            images = images.toMovieOrShowImages(),
            episodes = episodes.map { it.toRecord(showRemoteId, seasonNumber) },
        )
    }

    fun WireTvEpisode.toRecord(
        showRemoteId: RemoteId,
        seasonNumber: Int,
    ): ProviderRecord.TvEpisode {
        val showTmdbId = showRemoteId.id.toIntOrNull() ?: -1
        val episodeId = episodeRemoteId(showTmdbId, seasonNumber, episodeNumber)
        return ProviderRecord.TvEpisode(
            remoteId = episodeId,
            showRemoteId = showRemoteId,
            seasonNumber = seasonNumber,
            episodeNumber = episodeNumber,
            title = title,
            overview = overview.orEmpty(),
            airDate = airDate,
            // WireTvEpisode.runtime is in minutes; convert to Duration if present.
            runtime = runtime?.toDuration(),
            tmdbId = tmdbId,
            tmdbRating = ratings.tmdbRatingPercent(),
            credits = credits.toProviderCredits(),
            images = images.toEpisodeImages(),
        )
    }

    // ---- Remote id helpers --------------------------------------------------

    private val MOVIE_KIND = MediaKind.MOVIE.name.lowercase()
    private val TV_KIND = MediaKind.TV.name.lowercase()

    fun movieRemoteId(tmdbId: Int): RemoteId = RemoteId.parseOrThrow("$PROVIDER:$MOVIE_KIND:$tmdbId")

    fun showRemoteId(tmdbId: Int): RemoteId = RemoteId.parseOrThrow("$PROVIDER:$TV_KIND:$tmdbId")

    fun seasonRemoteId(
        showTmdbId: Int,
        seasonNumber: Int,
    ): RemoteId = RemoteId.parseOrThrow("$PROVIDER:$TV_KIND:$showTmdbId-$seasonNumber")

    fun episodeRemoteId(
        showTmdbId: Int,
        seasonNumber: Int,
        episodeNumber: Int,
    ): RemoteId = RemoteId.parseOrThrow("$PROVIDER:$TV_KIND:$showTmdbId-$seasonNumber-$episodeNumber")

    // ---- Internal helpers ---------------------------------------------------

    private fun WireCredits.toProviderCredits(): List<ProviderCredit> {
        val out = ArrayList<ProviderCredit>(cast.size + crew.size)
        cast.forEach { castCredit ->
            val person = castCredit.person ?: return@forEach
            out.add(
                ProviderCredit(
                    personName = person.name,
                    personTmdbId = person.tmdbId,
                    type = ProviderCreditType.CAST,
                    character = castCredit.character,
                    order = castCredit.order,
                    profileImageUrl = person.images.firstOrNull()?.url,
                ),
            )
        }
        crew.forEach { crewCredit ->
            val person = crewCredit.person ?: return@forEach
            out.add(
                ProviderCredit(
                    personName = person.name,
                    personTmdbId = person.tmdbId,
                    type = ProviderCreditType.CREW,
                    job = crewCredit.job,
                    profileImageUrl = person.images.firstOrNull()?.url,
                ),
            )
        }
        return out
    }

    private fun List<WireImage>.toMovieOrShowImages(): List<ProviderImageSource> = mapNotNull { it.toMovieOrShowImage() }

    private fun List<WireImage>.toEpisodeImages(): List<ProviderImageSource> = mapNotNull { it.toEpisodeImage() }

    private fun WireImage.toMovieOrShowImage(): ProviderImageSource? {
        val type = when (coverType) {
            WireCoverType.Poster -> ImageType.POSTER
            WireCoverType.Fanart -> ImageType.BACKDROP
            WireCoverType.Banner -> ImageType.BANNER
            WireCoverType.Headshot -> ImageType.PROFILE
            WireCoverType.Screenshot -> null
        } ?: return null
        return ProviderImageSource(remoteUrl = url, imageType = type)
    }

    private fun WireImage.toEpisodeImage(): ProviderImageSource? {
        val type = when (coverType) {
            WireCoverType.Screenshot, WireCoverType.Poster -> ImageType.POSTER
            WireCoverType.Fanart -> ImageType.BACKDROP
            WireCoverType.Banner, WireCoverType.Headshot -> null
        } ?: return null
        return ProviderImageSource(remoteUrl = url, imageType = type)
    }

    private fun List<WireRating>.tmdbRatingPercent(): Int? {
        val tmdb = firstOrNull { it.origin.equals("tmdb", ignoreCase = true) } ?: return null
        return (tmdb.value * 10).toInt()
    }

    private fun Int.toDuration(): Duration = this.minutes
}
