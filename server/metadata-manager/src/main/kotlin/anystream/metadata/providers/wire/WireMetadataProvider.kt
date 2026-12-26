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
import anystream.metadata.WIRE_URL
import anystream.metadata.core.api.ExternalIds
import anystream.metadata.core.api.MetadataProvider
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.core.api.QueriedEpisode
import anystream.metadata.core.bestMatch
import anystream.metadata.core.episodeTitleKey
import anystream.metadata.core.fetchImage
import anystream.metadata.core.findBestMatch
import anystream.metadata.core.findByOtherTitle
import anystream.metadata.core.hasSameWords
import anystream.metadata.core.isRelatedName
import anystream.metadata.core.toWords
import anystream.metadata.core.withSuperscript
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
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpStatusCode
import io.ktor.http.isSuccess
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.Json
import org.slf4j.LoggerFactory
import wire.client.WireApiClient
import wire.models.WireMovie
import wire.models.WireTvShow
import wire.models.api.WireMovieSearchResult
import wire.models.api.WireTvShowSearchResult
import kotlin.math.abs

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

    /** The published client can't ask for a current record. Older versions of the service ignore the parameter. */
    override suspend fun fetchCurrent(remoteId: RemoteId): WorkerOutcome<ProviderRecord> {
        val tmdbId = remoteId.id.toIntOrNull()
        if (remoteId.provider != WireMappers.PROVIDER || remoteId.kind != MediaKind.TV || tmdbId == null) return fetch(remoteId)
        val show = try {
            val response = httpClient.get("$WIRE_URL/tv/$tmdbId") { parameter("refresh", true) }
            if (response.status.isSuccess()) json.decodeFromString(WireTvShow.serializer(), response.bodyAsText()) else null
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.debug("Couldn't get the current record of {}", remoteId, e)
            null
        }
        return if (show == null) fetch(remoteId) else wireCall { show.toRecord() }
    }

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
        return httpClient.fetchImage(source)
    }

    // ---- Search helpers -----------------------------------------------------

    private suspend fun searchMovie(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            // Only a title that was found by another name may count as certain because of it.
            var otherTitles = emptyList<String>()
            var isOnlyOfName = false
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
                        val movie = named ?: results.findMovie(query.text, query.year)
                        isOnlyOfName = movie != null && results.count { hasSameWords(it.title, movie.title) } == 1
                        listOfNotNull(movie)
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
                    isOnlyOfName = isOnlyOfName,
                )
            }
        }

    private suspend fun searchTv(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            var otherTitles = emptyList<String>()
            var isOnlyOfName = false
            var isConfirmed = false
            val shows: List<WireTvShow> = when {
                query.remoteId != null -> {
                    val tmdbId = query.remoteId.id.toIntOrNull() ?: return@wireCall emptyList()
                    listOfNotNull(safeGetTvShow(tmdbId))
                }

                query.externalIds != null -> {
                    listOfNotNull(findTvShow(query.externalIds, query))
                }

                query.text != null && query.relatedTo != null -> {
                    listOfNotNull(findRelatedShow(query.text, query.relatedTo, query.episodes)).also { isConfirmed = it.isNotEmpty() }
                }

                query.text != null -> {
                    val results = wireApi.searchTv(query.text).tvShows
                    if (query.firstResultOnly) {
                        val named = results.findShowByOtherTitle(query.text, query.year)
                        val likeliest = named ?: results.findShow(query.text, query.year)
                        val show = likeliest?.let { results.findShowWithEpisodes(it, query) }
                        if (show?.tmdbId == named?.tmdbId) otherTitles = named?.otherTitles.orEmpty()
                        isOnlyOfName = show != null && results.count { hasSameWords(it.title, show.title) } == 1
                        isConfirmed = show != null && WireEpisodes(show).confirm(query.episodes)
                        listOfNotNull(show)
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
                    isOnlyOfName = isOnlyOfName,
                    isConfirmed = isConfirmed,
                )
            }
        }

    /**
     * [likeliest], or another result with a similar name that has the seasons or titles of the episodes when it doesn't.
     * The others are only loaded in this case.
     */
    private suspend fun List<WireTvShowSearchResult>.findShowWithEpisodes(
        likeliest: WireTvShow,
        query: ProviderQuery,
    ): WireTvShow {
        val fit = WireEpisodes(likeliest)
        if (query.episodes.isEmpty() || !fit.contradicts(query.episodes)) return likeliest
        val name = query.text ?: likeliest.title
        val others = othersThan(likeliest.tmdbId, name).mapNotNull { safeGetTvShow(it.tmdbId) }
        val titled = fit.countTitles(query.episodes)
        val best = others.maxByOrNull { WireEpisodes(it).countTitles(query.episodes) }
        if (best != null && WireEpisodes(best).run { confirm(query.episodes) && countTitles(query.episodes) > titled * 2 }) return best
        // Without titles only the seasons tell them apart, which isn't enough for another name or year.
        if (query.episodes.any { episodeTitleKey(it.title) != null }) return likeliest
        return others
            .filter { WireEpisodes(it).hasSeasons(query.episodes) }
            .singleOrNull { show -> hasSameWords(name, show.title) && (query.year == null || show.year == query.year) }
            ?: likeliest
    }

    private fun List<WireTvShowSearchResult>.othersThan(
        tmdbId: Int,
        name: String,
    ): List<WireTvShowSearchResult> =
        filter { it.tmdbId != tmdbId && isRelatedName(name, it.title) }
            .sortedWith(compareBy({ !hasSameWords(name, it.title) }, { !it.title.startsWith(name, ignoreCase = true) }))
            .take(MAX_OTHER_SHOWS)

    private suspend fun findRelatedShow(
        name: String,
        relatedTo: RemoteId,
        episodes: List<QueriedEpisode>,
    ): WireTvShow? {
        val tmdbId = relatedTo.id.toIntOrNull()?.takeIf { relatedTo.provider == WireMappers.PROVIDER } ?: return null
        return wireApi.searchTv(name).tvShows.othersThan(tmdbId, name).firstNotNullOfOrNull { result ->
            safeGetTvShow(result.tmdbId)?.takeIf { WireEpisodes(it).isRelated(name, episodes) }
        }
    }

    /** Compares the episodes of a show with those in the names of files. */
    private class WireEpisodes(
        private val show: WireTvShow,
    ) {
        private val seasons = show.seasons
            .filter { it.episodes.isNotEmpty() }
            .map { it.seasonNumber }
            .toSet()
        private val titles = show.seasons
            .flatMap { it.episodes }
            .mapNotNull { episodeTitleKey(it.title) }
            .toSet()

        private fun titlesOf(episodes: List<QueriedEpisode>): Set<String> = episodes.mapNotNull { episodeTitleKey(it.title) }.toSet()

        fun countTitles(episodes: List<QueriedEpisode>): Int = titlesOf(episodes).count { it in titles }

        /** Seasons named by their year are numbered from one elsewhere. */
        fun hasSeasons(episodes: List<QueriedEpisode>): Boolean =
            episodes.mapNotNull { it.seasonNumber }.filter { it in 1..MAX_SEASON }.all { it in seasons }

        fun confirm(episodes: List<QueriedEpisode>): Boolean {
            val count = countTitles(episodes)
            return count >= 2 && count * 2 >= titlesOf(episodes).size
        }

        /** The name of another show says little, so its titles have to be the same. A single one has to be an unusual one. */
        fun isRelated(
            name: String,
            episodes: List<QueriedEpisode>,
        ): Boolean {
            val named = titlesOf(episodes)
            val count = countTitles(episodes)
            if (count >= MIN_TITLES) return count * 2 >= named.size
            val isUnusual = count > 0 && count == named.size && named.any { it.length >= UNUSUAL_LENGTH }
            return (isUnusual && show.title.startsWith(name, ignoreCase = true)) || hasNumberedWords(episodes)
        }

        /** Whether the titles have the same words at the same numbers, for shows that call their episodes after the guests. */
        private fun hasNumberedWords(episodes: List<QueriedEpisode>): Boolean {
            val titled = episodes.filter { episodeTitleKey(it.title) != null }.distinct()
            val words = show.seasons.flatMap { it.episodes }.associate { (it.seasonNumber to it.episodeNumber) to it.title.toWords() }
            val count = titled.count { episode ->
                words[episode.seasonNumber to episode.episodeNumber]?.containsAll(episode.title.orEmpty().toWords()) == true
            }
            return count >= MIN_NUMBERED && count * 5 >= titled.size * 4
        }

        fun contradicts(episodes: List<QueriedEpisode>): Boolean {
            val count = titlesOf(episodes).size
            val hasOtherTitles = count >= MIN_TITLES && countTitles(episodes) * 4 < count
            return hasOtherTitles || (!hasSeasons(episodes) && !confirm(episodes))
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
    ): WireMovie? {
        val superscript = withSuperscript(title)?.takeIf { none { result -> hasSameWords(title, result.title) } }
        val found = superscript
            ?.let { wireApi.searchMovies(it).movies }
            ?.firstOrNull { hasSameWords(title, it.title) && (year == null || abs((it.year ?: 0) - year) <= 1) }
            ?: findBestMatch(title, year, WireMovieSearchResult::title, WireMovieSearchResult::year) {
                if (it == title) this else wireApi.searchMovies(it).movies
            }
        return found?.let { safeGetMovie(it.tmdbId) }
    }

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
        const val MAX_OTHER_SHOWS = 4
        const val MAX_SEASON = 1000
        const val MIN_TITLES = 3
        const val MIN_NUMBERED = 5

        /** Shorter titles are more often used by several shows. */
        const val UNUSUAL_LENGTH = 12
        val json = Json {
            ignoreUnknownKeys = true
            coerceInputValues = true
        }
    }
}
