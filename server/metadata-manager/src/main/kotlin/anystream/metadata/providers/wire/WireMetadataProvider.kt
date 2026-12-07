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
import anystream.metadata.core.findBestMatch
import anystream.metadata.providers.wire.WireMappers.toRecord
import anystream.models.MediaKind
import anystream.models.RemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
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
        return try {
            val response = httpClient.get(source.remoteUrl)
            if (!response.status.isSuccess()) {
                return WorkerOutcome.Failure.IoFailure(
                    cause = IllegalStateException("HTTP ${response.status.value} for ${source.remoteUrl}"),
                )
            }
            val bytes = response.bodyAsBytes()
            val mime = response.contentType()?.toString() ?: "application/octet-stream"
            WorkerOutcome.Success(ProviderImageBytes(bytes = bytes, mimeType = mime))
        } catch (e: Throwable) {
            logger.debug("Image fetch failed for {}", source.remoteUrl, e)
            WorkerOutcome.Failure.IoFailure(cause = e)
        }
    }

    // ---- Search helpers -----------------------------------------------------

    private suspend fun searchMovie(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            val movies: List<WireMovie> = when {
                query.remoteId != null -> {
                    val tmdbId = query.remoteId.id.toIntOrNull() ?: return@wireCall emptyList()
                    listOfNotNull(safeGetMovie(tmdbId))
                }

                query.externalIds != null -> {
                    listOfNotNull(findMovie(query.externalIds, query))
                }

                query.text != null -> {
                    val results = if (query.firstResultOnly) {
                        listOfNotNull(
                            findBestMatch(query.text, query.year, WireMovieSearchResult::title, WireMovieSearchResult::year) {
                                wireApi.searchMovies(it).movies
                            },
                        )
                    } else {
                        wireApi.searchMovies(query.text).movies
                    }
                    results
                        .map(WireMovieSearchResult::tmdbId)
                        .mapNotNull { safeGetMovie(it) }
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
                )
            }
        }

    private suspend fun searchTv(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            val shows: List<WireTvShow> = when {
                query.remoteId != null -> {
                    val tmdbId = query.remoteId.id.toIntOrNull() ?: return@wireCall emptyList()
                    listOfNotNull(safeGetTvShow(tmdbId))
                }

                query.externalIds != null -> {
                    listOfNotNull(findTvShow(query.externalIds, query))
                }

                query.text != null -> {
                    val response = wireApi.searchTv(query.text)
                    val results = if (query.firstResultOnly) {
                        listOfNotNull(
                            response.tvShows.bestMatch(query.text, query.year, WireTvShowSearchResult::title, WireTvShowSearchResult::year),
                        )
                    } else {
                        response.tvShows
                    }
                    results
                        .map(WireTvShowSearchResult::tmdbId)
                        .mapNotNull { safeGetTvShow(it) }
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
                )
            }
        }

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

    private inline fun <T> wireCall(block: () -> T): WorkerOutcome<T> =
        try {
            WorkerOutcome.Success(block())
        } catch (e: Throwable) {
            logger.debug("Wire provider call failed", e)
            WorkerOutcome.Failure.ProviderFailure(providerId = id.value, cause = e)
        }

    private companion object {
        /** How many search results are loaded to compare their ids. */
        const val MAX_CANDIDATES = 5
    }
}
