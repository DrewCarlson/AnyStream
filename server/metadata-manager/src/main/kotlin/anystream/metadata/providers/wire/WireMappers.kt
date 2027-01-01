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

import anystream.metadata.core.api.ProviderAlias
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderCollection
import anystream.metadata.core.api.ProviderCredit
import anystream.metadata.core.api.ProviderCreditType
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderOrder
import anystream.metadata.core.api.ProviderOrderEpisode
import anystream.metadata.core.api.ProviderOrders
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.api.ProviderReleaseDate
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.ReleaseDateType
import anystream.models.RemoteId
import anystream.models.TvNetwork
import anystream.models.api.DEFAULT_EPISODE_ORDER
import anystream.models.api.EpisodeOrderKind
import anystream.models.api.EpisodeOrderSource
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.toLocalDateTime
import wire.models.WireAlternativeTitle
import wire.models.WireArtworkList
import wire.models.WireArtworkType
import wire.models.WireAttribution
import wire.models.WireCastCredit
import wire.models.WireCastList
import wire.models.WireCertification
import wire.models.WireCoverType
import wire.models.WireCredits
import wire.models.WireImage
import wire.models.WireMovie
import wire.models.WireProvider
import wire.models.WireRating
import wire.models.WireTranslation
import wire.models.WireTvEpisode
import wire.models.WireTvEpisodeNumber
import wire.models.WireTvOrders
import wire.models.WireTvSeason
import wire.models.WireTvShow
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Pure Wire model -> [ProviderRecord] conversions. No DB access, no I/O.
 */
internal object WireMappers {
    const val PROVIDER = "wire"

    private val SEASON_TYPE = Regex("\\b(seasons?|parts?|arcs?|cours?)\\b", RegexOption.IGNORE_CASE)

    val WireMovie.otherTitles: List<String> get() = otherTitles(title, originalTitle, alternativeTitles, translations)

    /** Without the names of single seasons, as their files are numbered differently. */
    val WireTvShow.otherTitles: List<String>
        get() {
            val names = alternativeTitles.filterNot { SEASON_TYPE.containsMatchIn(it.type.orEmpty()) }
            return otherTitles(title, originalTitle, names, translations)
                .filterNot { it.startsWith("$title ", ignoreCase = true) || it.startsWith("$title:", ignoreCase = true) }
        }

    private fun otherTitles(
        title: String,
        originalTitle: String?,
        alternativeTitles: List<WireAlternativeTitle>,
        translations: List<WireTranslation>,
    ): List<String> =
        (listOf(originalTitle) + alternativeTitles.map { it.title } + translations.map { it.title })
            .filterNotNull()
            .filter { it.isNotBlank() && it != title }
            .distinct()

    fun WireMovie.toRecord(): ProviderRecord.Movie =
        ProviderRecord.Movie(
            remoteId = movieRemoteId(tmdbId),
            title = title,
            originalTitle = originalTitle,
            originalLanguage = originalLanguage,
            aliases = alternativeTitles.map { ProviderAlias(it.title, it.language) },
            year = year,
            overview = overview,
            tagline = tagline,
            runtime = runtime,
            releaseDate = findReleaseDate(),
            releaseDates = findReleaseDates(),
            certification = certifications.findPreferred()?.certification,
            certificationCountry = certifications.findPreferred()?.country,
            tmdbId = tmdbId,
            imdbId = imdbId,
            tmdbRating = ratings.tmdbRatingPercent(),
            genres = genres,
            companies = listOfNotNull(studio),
            credits = credits.toProviderCredits(),
            images = images.toMovieOrShowImages(),
            ratings = ratings.toProviderRatings(),
            trailerId = youtubeTrailerId,
            collection = collection?.let { collection ->
                ProviderCollection(
                    remoteId = "$PROVIDER:collection:${collection.tmdbId}",
                    name = collection.name,
                    movies = collection.movies.map { movieRemoteId(it.tmdbId) },
                )
            },
            recommendations = recommendations.map { movieRemoteId(it.tmdbId) },
            isAnime = isAnime,
            keywords = keywords,
            countries = originCountries,
        )

    fun WireTvShow.toRecord(): ProviderRecord.TvShow {
        val showId = showRemoteId(tmdbId)
        return ProviderRecord.TvShow(
            remoteId = showId,
            title = title,
            originalTitle = originalTitle,
            originalLanguage = originalLanguage,
            aliases = alternativeTitles.map { ProviderAlias(it.title, it.language) },
            overview = overview,
            status = status?.name,
            firstAirDate = firstAirDate,
            lastAirDate = lastAirDate,
            certification = certifications.findPreferred()?.certification,
            certificationCountry = certifications.findPreferred()?.country,
            tmdbId = tmdbId,
            imdbId = imdbId,
            tvdbId = tvdbId,
            tmdbRating = ratings.tmdbRatingPercent(),
            genres = genres,
            networks = networks
                .map { TvNetwork(it.name, it.tmdbId, it.originCountry) }
                .ifEmpty { listOfNotNull(network?.let(::TvNetwork)) },
            credits = credits.toProviderCredits(),
            images = images.toMovieOrShowImages(),
            ratings = ratings.toProviderRatings(),
            trailerId = youtubeTrailerId,
            recommendations = recommendations.map { showRemoteId(it.tmdbId) },
            isAnime = isAnime,
            keywords = keywords,
            countries = originCountries,
            seasons = seasons.map { it.toRecord(showId) },
            order = order,
            orderSources = orders.firstOrNull { it.id == order }?.let { applied -> orderSources.toSources(applied.source) }.orEmpty(),
        )
    }

    fun WireTvOrders.toProviderOrders(): ProviderOrders {
        val positions = positions(null)
        val remoteIds = positions.mapValues { (_, number) -> episodeRemoteId(tmdbId, number.season, number.episode) }
        val extraTitles = extraEpisodes.associate { it.id to it.title }

        fun episodesOf(positions: Map<String, WireTvEpisodeNumber>) =
            positions.mapNotNull { (id, number) ->
                val remoteId = remoteIds[id]
                if (remoteId == null && id !in extraTitles) return@mapNotNull null
                ProviderOrderEpisode(number.season, number.episode, remoteId, title = extraTitles[id].takeIf { remoteId == null })
            }

        val regular = positions.values.filter { it.season > 0 }
        return ProviderOrders(
            default = ProviderOrder(
                id = DEFAULT_EPISODE_ORDER,
                name = "Default",
                kind = EpisodeOrderKind.DEFAULT,
                source = WireProvider.TMDB,
                seasonCount = regular.map { it.season }.distinct().size,
                episodeCount = regular.size,
                episodes = episodesOf(positions),
            ),
            others = orders.map { (order) ->
                ProviderOrder(
                    id = order.id,
                    name = order.name,
                    kind = EpisodeOrderKind.entries.firstOrNull { it.name == order.kind.name } ?: EpisodeOrderKind.OTHER,
                    source = order.source,
                    seasonCount = order.seasonCount,
                    episodeCount = order.episodeCount,
                    episodes = episodesOf(positions(order.id)),
                    otherIds = order.otherIds,
                )
            },
            otherTitles = remoteIds.mapNotNull { (id, remoteId) -> alternativeTitle(id)?.let { remoteId to it } }.toMap(),
            sources = sources.toSources(),
        )
    }

    private fun List<WireAttribution>.toSources(source: String? = null): List<EpisodeOrderSource> =
        filter { source == null || it.provider == source }.map { EpisodeOrderSource(it.provider, it.text, it.url) }

    private fun List<WireCertification>.findPreferred(): WireCertification? = find { it.country == "US" } ?: firstOrNull()

    fun WireTvSeason.toRecord(showRemoteId: RemoteId): ProviderRecord.TvSeason {
        val showTmdbId = showRemoteId.id.toIntOrNull() ?: -1
        val seasonId = seasonRemoteId(showTmdbId, seasonNumber)
        return ProviderRecord.TvSeason(
            remoteId = seasonId,
            showRemoteId = showRemoteId,
            seasonNumber = seasonNumber,
            title = title ?: if (seasonNumber == 0) "Specials" else "Season $seasonNumber",
            overview = overview.orEmpty(),
            airDate = airDate,
            // Seasons of other orders have none.
            tmdbId = tmdbId.takeIf { it > 0 },
            images = images.toMovieOrShowImages(),
            episodes = episodes.map { it.toRecord(showRemoteId, seasonNumber) },
        )
    }

    fun WireTvEpisode.toRecord(
        showRemoteId: RemoteId,
        seasonNumber: Int,
    ): ProviderRecord.TvEpisode {
        val showTmdbId = showRemoteId.id.toIntOrNull() ?: -1
        // The id stays the same in every order.
        val episodeId = episodeRemoteId(showTmdbId, defaultSeasonNumber ?: seasonNumber, defaultEpisodeNumber ?: episodeNumber)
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

    /** The premiere can be that of a restored version, long after the first release. */
    private fun WireMovie.findReleaseDate(): Instant? {
        val year = year?.takeIf { isRerelease() } ?: return findFirstDate()
        return LocalDate(year, 1, 1).atStartOfDayIn(TimeZone.UTC)
    }

    private fun WireMovie.findFirstDate(): Instant? =
        listOfNotNull(premiere, theatricalRelease, digitalRelease, physicalRelease).minOrNull()

    /** Festivals and local releases can be around the turn of the year, so those a year later still count as the first ones. */
    private fun WireMovie.isRerelease(): Boolean {
        val year = year ?: return false
        return findFirstDate()?.let { it.toLocalDateTime(TimeZone.UTC).year > year + 1 } == true
    }

    /** The provider doesn't say in which countries. */
    private fun WireMovie.findReleaseDates(): List<ProviderReleaseDate> {
        val home = listOf(ReleaseDateType.DIGITAL to digitalRelease, ReleaseDateType.DISC to physicalRelease)
        val public = listOf(ReleaseDateType.PREMIERE to premiere, ReleaseDateType.CINEMA to theatricalRelease)
        // An old movie that comes back into cinemas could be found long before.
        val ofYear = year?.takeIf { isRerelease() }?.let { ProviderReleaseDate(ReleaseDateType.OTHER, LocalDate(it, 12, 31)) }
        return (if (ofYear == null) public + home else home)
            .mapNotNull { (type, time) -> time?.let { ProviderReleaseDate(type, it.toLocalDateTime(TimeZone.UTC).date) } }
            .plus(listOfNotNull(ofYear))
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

    fun WireCastList.toProviderCast() = ProviderCast(cast.mapNotNull { it.toProviderCredit() }, isComplete)

    private fun WireCastCredit.toProviderCredit(): ProviderCredit? {
        val person = person ?: return null
        return ProviderCredit(
            personName = person.name,
            // It is 0 for people that only AniList knows.
            personTmdbId = person.tmdbId.takeIf { it > 0 },
            type = ProviderCreditType.CAST,
            character = character,
            order = order,
            profileImageUrl = person.images.firstOrNull()?.url,
            personAnilistId = person.anilistId,
            language = language?.ifBlank { null },
            characterIds = characterIds,
        )
    }

    private fun WireCredits.toProviderCredits(): List<ProviderCredit> {
        val out = ArrayList<ProviderCredit>(cast.size + crew.size)
        cast.mapNotNullTo(out) { it.toProviderCredit() }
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

    /** Without the ratings, because the service already sorts by them and by the number of votes. */
    fun WireArtworkList.toImages(): List<ProviderImageSource> =
        images.mapNotNull { artwork ->
            val type = when (artwork.type) {
                WireArtworkType.Poster, WireArtworkType.Still -> ImageType.POSTER
                WireArtworkType.Backdrop -> ImageType.BACKDROP
                WireArtworkType.Logo -> ImageType.LOGO
                WireArtworkType.Other -> null
            } ?: return@mapNotNull null
            ProviderImageSource(
                remoteUrl = artwork.url,
                imageType = type,
                thumbnailUrl = artwork.thumbnailUrl,
                width = artwork.width,
                height = artwork.height,
                language = artwork.language,
            )
        }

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
        return (tmdb.value * 10).roundToInt()
    }

    /** One rating per site, the one of the critics if it has several. */
    private fun List<WireRating>.toProviderRatings(): List<ProviderRating> =
        groupBy { it.origin.lowercase() }.map { (source, ratings) ->
            val rating = ratings.firstOrNull { it.type.equals("critic", ignoreCase = true) } ?: ratings.first()
            ProviderRating(source = source, value = rating.value, votes = rating.count)
        }

    private fun Int.toDuration(): Duration = this.minutes
}
