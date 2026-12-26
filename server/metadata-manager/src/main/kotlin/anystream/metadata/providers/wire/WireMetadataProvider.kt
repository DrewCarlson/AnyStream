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

import anystream.commands.WorkerOutcome
import anystream.di.ServerScope
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.bestMatch
import anystream.metadata.core.fetchImage
import anystream.metadata.core.findBestMatch
import anystream.metadata.core.findByOtherTitle
import anystream.metadata.providers.wire.WireMappers.otherTitles
import anystream.metadata.providers.wire.WireMappers.toRecord
import anystream.models.MediaKind
import anystream.models.RemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import wire.client.WireApiClient
import wire.models.WireMovie
import wire.models.WireTvShow
import wire.models.api.WireMovieSearchResult
import wire.models.api.WireTvShowSearchResult

/**
 * DTO-only [MetadataProvider] backed by the AnyStream Wire metadata service.
 *
 * No DB writes, no on-disk image caching; those concerns belong to the
 * metadata-manager core. See plan §2.6.
 */
@SingleIn(ServerScope::class)
@ContributesIntoSet(scope = ServerScope::class, binding = binding<MetadataProvider>())
@Inject
class WireMetadataProvider(
    private val wireApi: WireApiClient,
    private val httpClient: HttpClient,
) : MetadataProvider {
    private val logger = LoggerFactory.getLogger(this::class.java)

    override val id: ProviderId = ProviderId(WireMappers.PROVIDER)

    override val mediaKinds: Set<MediaKind> = setOf(MediaKind.MOVIE, MediaKind.TV)

    override suspend fun search(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> {
        return when (query.mediaKind) {
            MediaKind.MOVIE -> searchMovie(query)
            MediaKind.TV -> searchTv(query)
            else -> WorkerOutcome.Failure.UnsupportedMediaKind
        }
    }

    override suspend fun fetch(remoteId: RemoteId): WorkerOutcome<ProviderRecord> {
        if (remoteId.provider != WireMappers.PROVIDER) {
            return WorkerOutcome.Failure.ProviderFailure(
                providerId = id.value,
                cause = IllegalArgumentException("RemoteId provider mismatch: ${remoteId.canonical}"),
            )
        }
        val tmdbId = remoteId.id.toIntOrNull()
            ?: return WorkerOutcome.Failure.ParserFailure("Non-numeric tmdbId in RemoteId: ${remoteId.canonical}")
        return when (remoteId.kind) {
            MediaKind.MOVIE -> wireCall { wireApi.getMovie(tmdbId).toRecord() }
            MediaKind.TV -> wireCall { wireApi.getTvShow(tmdbId).toRecord() }
            else -> WorkerOutcome.Failure.UnsupportedMediaKind
        }
    }

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
        return httpClient.fetchImage(source)
    }

    // ---- Search helpers -----------------------------------------------------

    private suspend fun searchMovie(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            // Only a title that was found by another name may count as certain because of it.
            var otherTitles = emptyList<String>()
            val movies: List<WireMovie> = when {
                query.remoteId != null -> {
                    val tmdbId = query.remoteId.id.toIntOrNull() ?: return@wireCall emptyList()
                    listOfNotNull(safeGetMovie(tmdbId))
                }

                query.externalIds != null -> {
                    listOfNotNull(findMovie(query.externalIds, query))
                }

                query.text != null -> {
                    val results = wireApi.searchMovies(query.text).movies
                    if (query.firstResultOnly) {
                        val named = results.findMovieByOtherTitle(query.text, query.year)
                        otherTitles = named?.otherTitles.orEmpty()
                        listOfNotNull(named ?: results.findMovie(query.text, query.year))
                    } else {
                        results.mapNotNull { safeGetMovie(it.tmdbId) }
                    }
                }

                else -> {
                    emptyList()
                }
            }
            movies.map { wireMovie ->
                val record = wireMovie.toRecord()
                ProviderMatch(
                    providerId = id,
                    remoteId = record.remoteId,
                    mediaKind = MediaKind.MOVIE,
                    title = record.title,
                    year = record.year,
                    overview = record.overview,
                    images = record.images,
                    otherTitles = otherTitles,
                )
            }
        }

    private suspend fun searchTv(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            var otherTitles = emptyList<String>()
            val shows: List<WireTvShow> = when {
                query.remoteId != null -> {
                    val tmdbId = query.remoteId.id.toIntOrNull() ?: return@wireCall emptyList()
                    listOfNotNull(safeGetTvShow(tmdbId))
                }

                query.externalIds != null -> {
                    listOfNotNull(findTvShow(query.externalIds, query))
                }

                query.text != null -> {
                    val results = wireApi.searchTv(query.text).tvShows
                    if (query.firstResultOnly) {
                        val named = results.findShowByOtherTitle(query.text, query.year)
                        otherTitles = named?.otherTitles.orEmpty()
                        listOfNotNull(named ?: results.findShow(query.text, query.year))
                    } else {
                        results.mapNotNull { safeGetTvShow(it.tmdbId) }
                    }
                }

                else -> {
                    emptyList()
                }
            }
            shows.map { wireShow ->
                val record = wireShow.toRecord()
                ProviderMatch(
                    providerId = id,
                    remoteId = record.remoteId,
                    mediaKind = MediaKind.TV,
                    title = record.title,
                    year = record.firstAirDate?.toLocalDateTime(TimeZone.UTC)?.year,
                    overview = record.overview,
                    images = record.images,
                    otherTitles = otherTitles,
                )
            }
        }

    private suspend fun List<WireMovieSearchResult>.findMovieByOtherTitle(
        title: String,
        year: Int?,
    ): WireMovie? =
        findByOtherTitle(
            title = title,
            year = year,
            titleOf = WireMovieSearchResult::title,
            yearOf = WireMovieSearchResult::year,
            load = { safeGetMovie(it.tmdbId) },
            otherTitlesOf = { it.otherTitles },
        )

    private suspend fun List<WireMovieSearchResult>.findMovie(
        title: String,
        year: Int?,
    ): WireMovie? =
        findBestMatch(title, year, WireMovieSearchResult::title, WireMovieSearchResult::year) {
            if (it == title) this else wireApi.searchMovies(it).movies
        }?.let { safeGetMovie(it.tmdbId) }

    private suspend fun List<WireTvShowSearchResult>.findShowByOtherTitle(
        title: String,
        year: Int?,
    ): WireTvShow? =
        findByOtherTitle(
            title = title,
            year = year,
            titleOf = WireTvShowSearchResult::title,
            yearOf = WireTvShowSearchResult::year,
            load = { safeGetTvShow(it.tmdbId) },
            otherTitlesOf = { it.otherTitles },
        )

    private suspend fun List<WireTvShowSearchResult>.findShow(
        title: String,
        year: Int?,
    ): WireTvShow? = bestMatch(title, year, WireTvShowSearchResult::title, WireTvShowSearchResult::year)?.let { safeGetTvShow(it.tmdbId) }

    /** The service only knows its own ids, others are compared with those of the likeliest search results. */
    private suspend fun findMovie(
        ids: ExternalIds,
        query: ProviderQuery,
    ): WireMovie? {
        ids.tmdb?.let { id -> safeGetMovie(id)?.let { return it } }
        if (ids.imdb == null || query.text == null) return null
        return wireApi
            .searchMovies(query.text)
            .movies
            .sortedBy { it.year != query.year }
            .take(MAX_CANDIDATES)
            .firstNotNullOfOrNull { result -> safeGetMovie(result.tmdbId)?.takeIf { it.imdbId == ids.imdb } }
    }

    private suspend fun findTvShow(
        ids: ExternalIds,
        query: ProviderQuery,
    ): WireTvShow? {
        ids.tmdb?.let { id -> safeGetTvShow(id)?.let { return it } }
        if ((ids.imdb == null && ids.tvdb == null) || query.text == null) return null
        return wireApi
            .searchTv(query.text)
            .tvShows
            .sortedBy { it.year != query.year }
            .take(MAX_CANDIDATES)
            .firstNotNullOfOrNull { result ->
                safeGetTvShow(result.tmdbId)?.takeIf { show ->
                    (ids.tvdb != null && show.tvdbId == ids.tvdb) || (ids.imdb != null && show.imdbId == ids.imdb)
                }
            }
    }

    private suspend fun safeGetMovie(tmdbId: Int): WireMovie? =
        try {
            wireApi.getMovie(tmdbId)
        } catch (e: ResponseException) {
            if (e.response.status == HttpStatusCode.NotFound) null else throw e
        }

    private suspend fun safeGetTvShow(tmdbId: Int): WireTvShow? =
        try {
            wireApi.getTvShow(tmdbId)
        } catch (e: ResponseException) {
            if (e.response.status == HttpStatusCode.NotFound) null else throw e
        }

    private suspend inline fun <T> wireCall(block: () -> T): WorkerOutcome<T> =
        try {
            WorkerOutcome.Success(block())
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.debug("Wire provider call failed", e)
            WorkerOutcome.Failure.ProviderFailure(providerId = id.value, cause = e)
        }

    private companion object {
        /** How many search results are loaded to compare their ids. */
        const val MAX_CANDIDATES = 5
    }
}
