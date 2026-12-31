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
package anystream.service.acquisition

import anystream.acquisition.AcquisitionException
import anystream.data.MetadataDbQueries
import anystream.db.MetadataDao
import anystream.db.isAnimeByMetadata
import anystream.di.ServerScope
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Rating
import anystream.models.RemoteId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MovieResponse
import anystream.models.api.PolicyUse
import anystream.models.api.TvShowResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

private const val MAX_RESULTS = 20
private const val MAX_OVERVIEW_LENGTH = 500

/** A search result of the metadata provider, with what the server has of it. */
class FoundTitle(
    match: ProviderMatch,
    /** Null when the server doesn't have it, or the user can't see it. */
    stored: Metadata?,
    /** Whether the user can play something of it. */
    val hasFiles: Boolean,
) {
    val remoteId: String = match.remoteId.canonical
    val mediaKind: MediaKind = match.mediaKind
    val title: String = match.title

    /** Like everywhere else, while a search has the one in the main country. */
    val year: Int? = stored?.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year ?: match.firstYear ?: match.year
    val overview: String? = match.overview?.take(MAX_OVERVIEW_LENGTH)
    val posterUrl: String? = match.images.firstOrNull { it.imageType == ImageType.POSTER }?.remoteUrl
    val metadataId: MetadataId? = stored?.id
}

/**
 * Finds movies and shows at the metadata provider, which doesn't know age limits. Nothing is stored for that.
 *
 * Throws an [AcquisitionException] when the provider doesn't answer or doesn't have a title.
 */
@SingleIn(ServerScope::class)
@Inject
class TitleLookup(
    private val metadata: CoreMetadataService,
    private val metadataDao: MetadataDao,
    private val queries: MetadataDbQueries,
    private val clock: Clock,
) {
    suspend fun search(
        text: String,
        kind: MediaKind,
    ): List<ProviderMatch> =
        metadata
            .search(ProviderQuery(kind, text = text))
            .getOrThrow()
            .distinctBy { it.remoteId }
            .take(MAX_RESULTS)

    /** In the order of the [matches]. */
    suspend fun findPresent(
        matches: List<ProviderMatch>,
        access: ContentAccess,
    ): List<FoundTitle> {
        val present = matches.mapNotNull { findStored(it.remoteId.canonical, access) }.associateBy { it.remoteId }
        val withFiles = metadataDao.findPlayableTitles(present.values.map { it.id }, access).map { it.id }.toSet()
        return matches.map { match ->
            val stored = present[match.remoteId.canonical]
            FoundTitle(match, stored, hasFiles = stored != null && stored.id in withFiles)
        }
    }

    suspend fun load(remoteId: RemoteId): ProviderRecord = metadata.fetch(remoteId).getTitleOrThrow()

    /** A title that the user can see, by its own id or that of the provider. */
    suspend fun findStored(
        id: String,
        access: ContentAccess,
    ): Metadata? = metadataDao.find(MetadataId(id), access)

    /** The page of a title, which has the id of the provider when the server doesn't have it. Null when it isn't a movie or show. */
    suspend fun findPage(
        id: String,
        access: ContentAccess,
        userId: UserId?,
    ): MediaLookupResponse? {
        val remoteId = parseTitleId(id) ?: return null
        findStored(remoteId.canonical, access)
            ?.let { findStoredPage(it.id, access, userId) }
            ?.let { return it }
        return createPage(load(remoteId))
    }

    suspend fun findStoredPage(
        id: MetadataId,
        access: ContentAccess,
        userId: UserId?,
        includeLinks: Boolean = true,
    ): MediaLookupResponse? = queries.findMediaById(id, access, includeLinks, includePlaybackStateForUser = userId)

    /** Null for seasons and episodes. */
    fun createPage(record: ProviderRecord): MediaLookupResponse? = record.toResponse(clock.now())
}

/** Null for seasons, episodes and everything that isn't downloaded. */
internal fun parseTitleId(id: String): RemoteId? =
    RemoteId.parse(id)?.takeIf { (it.kind == MediaKind.MOVIE || it.kind == MediaKind.TV) && it.extras == null }

internal fun Metadata.supportedKind(): MediaKind? =
    when (mediaType) {
        MediaType.MOVIE -> MediaKind.MOVIE
        MediaType.TV_SHOW -> MediaKind.TV
        else -> null
    }

/** What a title gets as long as nobody knows whether it's anime. */
internal val MediaKind.use: PolicyUse get() = if (this == MediaKind.MOVIE) PolicyUse.MOVIES else PolicyUse.SHOWS

internal val ProviderRecord.policyUse: PolicyUse
    get() {
        val isAnime = when (this) {
            is ProviderRecord.Movie -> isAnimeByMetadata(isAnime, originalLanguage, genres)
            is ProviderRecord.TvShow -> isAnimeByMetadata(isAnime, originalLanguage, genres)
            is ProviderRecord.TvSeason, is ProviderRecord.TvEpisode -> false
        }
        return if (isAnime) PolicyUse.ANIME else remoteId.kind.use
    }

/** Like the page of a title of the server, whose id is that of the provider. Its people only have ids once they are stored. */
private fun ProviderRecord.toResponse(now: Instant): MediaLookupResponse? =
    when (this) {
        is ProviderRecord.Movie -> {
            MovieResponse(
                Movie(
                    id = MetadataId(remoteId.canonical),
                    title = title,
                    overview = overview.orEmpty(),
                    tagline = tagline,
                    tmdbId = tmdbId ?: -1,
                    imdbId = imdbId,
                    runtime = runtime ?: Duration.ZERO,
                    releaseDate = releaseDate,
                    createdAt = now,
                    tmdbRating = tmdbRating,
                    contentRating = certification,
                    remoteId = remoteId.canonical,
                ),
                extras = toExtras(originalTitle, ratings, trailerId, images, genres),
            )
        }

        is ProviderRecord.TvShow -> {
            TvShowResponse(
                tvShow = TvShow(
                    id = MetadataId(remoteId.canonical),
                    name = title,
                    tmdbId = tmdbId ?: -1,
                    overview = overview.orEmpty(),
                    firstAirDate = firstAirDate,
                    createdAt = now,
                    tmdbRating = tmdbRating,
                    contentRating = certification,
                    remoteId = remoteId.canonical,
                ),
                seasons = seasons.map { season ->
                    TvSeason(
                        id = MetadataId(season.remoteId.canonical),
                        name = season.title ?: "Season ${season.seasonNumber}",
                        overview = season.overview.orEmpty(),
                        seasonNumber = season.seasonNumber,
                        airDate = season.airDate,
                        tmdbId = season.tmdbId,
                        remoteId = season.remoteId.canonical,
                        episodeCount = season.episodes.size.takeIf { it > 0 },
                    )
                },
                extras = toExtras(originalTitle, ratings, trailerId, images, genres),
            )
        }

        is ProviderRecord.TvSeason, is ProviderRecord.TvEpisode -> {
            null
        }
    }

private fun toExtras(
    originalTitle: String?,
    ratings: List<ProviderRating>,
    trailerId: String?,
    images: List<ProviderImageSource>,
    genres: List<String>,
): MediaExtras {
    fun findUrl(type: ImageType) = images.firstOrNull { it.imageType == type }?.remoteUrl
    return MediaExtras(
        originalTitle = originalTitle,
        ratings = ratings.map { Rating(it.source, it.value, it.votes) },
        trailerId = trailerId,
        posterUrl = findUrl(ImageType.POSTER),
        backdropUrl = findUrl(ImageType.BACKDROP),
        genreNames = genres,
    )
}
