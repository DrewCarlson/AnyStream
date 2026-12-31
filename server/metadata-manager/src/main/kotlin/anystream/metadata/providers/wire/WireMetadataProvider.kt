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
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderOrders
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
import anystream.metadata.providers.wire.WireMappers.toImages
import anystream.metadata.providers.wire.WireMappers.toProviderCast
import anystream.metadata.providers.wire.WireMappers.toProviderOrders
import anystream.metadata.providers.wire.WireMappers.toRecord
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.RemoteId
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.client.HttpClient
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.slf4j.LoggerFactory
import wire.client.WireApiClient
import wire.models.WireArtworkList
import wire.models.WireCastList
import wire.models.WireMovie
import wire.models.WireTvShow
import wire.models.api.WireMovieSearchResult
import wire.models.api.WireTvShowSearchResult
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds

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

    private val waits = WireWaits()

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
            MediaKind.MOVIE -> wireCall { getMovie(tmdbId).toRecord() }
            MediaKind.TV -> wireCall { getTvShow(tmdbId).toRecord() }
            else -> WorkerOutcome.Failure.UnsupportedMediaKind
        }
    }

    override suspend fun fetchCurrent(remoteId: RemoteId): WorkerOutcome<ProviderRecord> {
        val tmdbId = findTmdbId(remoteId) ?: return fetch(remoteId)
        return wireCall { getTvShow(tmdbId, isCurrent = true).toRecord() }
    }

    /** An order that doesn't exist anymore is refused, and older services ignore it. */
    override suspend fun fetchInOrder(
        showId: RemoteId,
        order: String,
        isCurrent: Boolean,
    ): WorkerOutcome<ProviderRecord> {
        val tmdbId = findTmdbId(showId) ?: return fetch(showId)
        return wireCall {
            val arranged = try {
                getTvShow(tmdbId, isCurrent = isCurrent, order = order)
            } catch (e: ResponseException) {
                if (e.response.status != HttpStatusCode.BadRequest) throw e
                getTvShow(tmdbId, isCurrent = isCurrent)
            }
            // It can be stored with another id by now.
            arranged.toRecord().run { if (this.order == null) this else copy(order = order) }
        }
    }

    override suspend fun findOrders(showId: RemoteId): WorkerOutcome<ProviderOrders?> {
        val tmdbId = findTmdbId(showId) ?: return WorkerOutcome.Success(null)
        return wireCall { waits.ask("orders/$tmdbId", isOptional = true) { wireApi.getTvShowOrders(tmdbId) }?.toProviderOrders() }
    }

    /** Older services don't know this request, and answer like for an unknown title. */
    override suspend fun findCast(
        remoteId: RemoteId,
        dubLanguage: String,
    ): WorkerOutcome<ProviderCast?> {
        val tmdbId = remoteId.id.toIntOrNull()?.takeIf { remoteId.provider == WireMappers.PROVIDER } ?: return WorkerOutcome.Success(null)
        val languages = listOf(dubLanguage)
        return when (remoteId.kind) {
            MediaKind.MOVIE -> wireCall { askForCast("movie/$tmdbId") { wireApi.getMovieCast(tmdbId, languages) } }
            MediaKind.TV -> wireCall { askForCast("show/$tmdbId") { wireApi.getTvShowCast(tmdbId, languages) } }
            else -> WorkerOutcome.Success(null)
        }
    }

    private suspend fun askForCast(
        key: String,
        question: suspend () -> WireCastList?,
    ): ProviderCast? = waits.ask("cast/$key", isOptional = true, question = question)?.toProviderCast()

    private fun findTmdbId(showId: RemoteId): Int? =
        showId.takeIf { it.provider == WireMappers.PROVIDER && it.kind == MediaKind.TV }?.id?.toIntOrNull()

    /** All pictures of the title, or those of its record when the service has no list of them. */
    override suspend fun findImages(
        remoteId: RemoteId,
        rootId: RemoteId,
    ): WorkerOutcome<List<ProviderImageSource>> =
        when (val found = wireCall { findArtwork(remoteId) }) {
            is WorkerOutcome.Success -> {
                val artwork = found.value
                if (artwork == null) super.findImages(remoteId, rootId) else WorkerOutcome.Success(artwork.toImages())
            }

            is WorkerOutcome.Failure -> {
                found
            }
        }

    /** Null when the service doesn't know the title, or is too old for this. */
    private suspend fun findArtwork(remoteId: RemoteId): WireArtworkList? {
        if (remoteId.provider != WireMappers.PROVIDER) return null
        // Seasons and episodes add their numbers to the id of the show.
        val numbers = remoteId.canonical
            .substringAfterLast(':')
            .split('-')
            .map { it.toIntOrNull() ?: return null }
        return when (remoteId.kind) {
            MediaKind.MOVIE -> {
                numbers.singleOrNull()?.let { wireApi.getMovieImages(it) }
            }

            MediaKind.TV -> {
                when (numbers.size) {
                    1 -> wireApi.getTvShowImages(numbers[0])
                    2 -> wireApi.getTvSeasonImages(numbers[0], numbers[1])
                    3 -> wireApi.getTvEpisodeImages(numbers[0], numbers[1], numbers[2])
                    else -> null
                }
            }

            else -> {
                null
            }
        }
    }

    override suspend fun fetchImageBytes(source: ProviderImageSource): WorkerOutcome<ProviderImageBytes> {
        return httpClient.fetchImage(source)
    }

    // ---- Search helpers -----------------------------------------------------

    private suspend fun searchMovie(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            if (query.isByUser) {
                return@wireCall searchMovies(query.text.orEmpty(), isByUser = true).toMatches(
                    load = { safeGetMovie(it.tmdbId, isByUser = true)?.toMatch() },
                    toMatch = { createMatch(WireMappers.movieRemoteId(it.tmdbId), MediaKind.MOVIE, it.title, it.year, it.posterUrl) },
                )
            }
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
                    val results = searchMovies(query.text)
                    val named = results.findMovieByOtherTitle(query.text, query.year)
                    otherTitles = named?.otherTitles.orEmpty()
                    val movie = named ?: results.findMovie(query.text, query.year)
                    isOnlyOfName = movie != null && results.count { hasSameWords(it.title, movie.title) } == 1
                    listOfNotNull(movie)
                }

                else -> {
                    emptyList()
                }
            }
            movies.map { it.toMatch().copy(otherTitles = otherTitles, isOnlyOfName = isOnlyOfName) }
        }

    private suspend fun searchTv(query: ProviderQuery): WorkerOutcome<List<ProviderMatch>> =
        wireCall {
            if (query.isByUser) {
                return@wireCall searchTv(query.text.orEmpty(), isByUser = true).toMatches(
                    load = { safeGetTvShow(it.tmdbId, isByUser = true)?.toMatch() },
                    toMatch = { createMatch(WireMappers.showRemoteId(it.tmdbId), MediaKind.TV, it.title, it.year, it.posterUrl) },
                )
            }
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
                    val results = searchTv(query.text)
                    val named = results.findShowByOtherTitle(query.text, query.year)
                    val likeliest = named ?: results.findShow(query.text, query.year)
                    val show = likeliest?.let { results.findShowWithEpisodes(it, query) }
                    if (show?.tmdbId == named?.tmdbId) otherTitles = named?.otherTitles.orEmpty()
                    isOnlyOfName = show != null && results.count { hasSameWords(it.title, show.title) } == 1
                    isConfirmed = show != null && WireEpisodes(show).confirm(query.episodes)
                    listOfNotNull(show)
                }

                else -> {
                    emptyList()
                }
            }
            shows.map { it.toMatch().copy(otherTitles = otherTitles, isOnlyOfName = isOnlyOfName, isConfirmed = isConfirmed) }
        }

    /** Whoever searches wants to see all results soon, and can't wait for titles that Wire has to load first. */
    private val ProviderQuery.isByUser: Boolean
        get() = remoteId == null && externalIds == null && text != null && !firstResultOnly

    /** Titles have an id of their own. */
    private val provider: ProviderId get() = id

    private fun WireMovie.toMatch(): ProviderMatch =
        toRecord().run {
            val firstYear = releaseDate?.toLocalDateTime(TimeZone.UTC)?.year
            ProviderMatch(provider, remoteId, MediaKind.MOVIE, title, year, overview, images, firstYear)
        }

    private fun WireTvShow.toMatch(): ProviderMatch =
        toRecord().run {
            ProviderMatch(provider, remoteId, MediaKind.TV, title, firstAirDate?.toLocalDateTime(TimeZone.UTC)?.year, overview, images)
        }

    private fun createMatch(
        remoteId: RemoteId,
        mediaKind: MediaKind,
        title: String,
        year: Int?,
        posterUrl: String?,
    ) = ProviderMatch(
        providerId = provider,
        remoteId = remoteId,
        mediaKind = mediaKind,
        title = title,
        year = year,
        images = listOfNotNull(posterUrl?.let { ProviderImageSource(it, ImageType.POSTER) }),
    )

    /** With the details of all results that can be loaded in a few seconds, and only what the search tells about the others. */
    private suspend fun <T> List<T>.toMatches(
        load: suspend (T) -> ProviderMatch?,
        toMatch: (T) -> ProviderMatch,
    ): List<ProviderMatch> =
        coroutineScope {
            val permits = Semaphore(MAX_PARALLEL_RESULTS)
            map { result ->
                async {
                    try {
                        withTimeout(MAX_RESULTS_TIME) { permits.withPermit { load(result) } }
                    } catch (e: Exception) {
                        currentCoroutineContext().ensureActive()
                        logger.debug("The details of a search result aren't available", e)
                        toMatch(result)
                    }
                }
            }.awaitAll().filterNotNull()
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
        return searchTv(name).othersThan(tmdbId, name).firstNotNullOfOrNull { result ->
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
            ?.let { searchMovies(it) }
            ?.firstOrNull { hasSameWords(title, it.title) && (year == null || abs((it.year ?: 0) - year) <= 1) }
            ?: findBestMatch(title, year, WireMovieSearchResult::title, WireMovieSearchResult::year) {
                if (it == title) this else searchMovies(it)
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
        return searchMovies(query.text)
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
        return searchTv(query.text)
            .sortedBy { it.year != query.year }
            .take(MAX_CANDIDATES)
            .firstNotNullOfOrNull { result ->
                safeGetTvShow(result.tmdbId)?.takeIf { show ->
                    (ids.tvdb != null && show.tvdbId == ids.tvdb) || (ids.imdb != null && show.imdbId == ids.imdb)
                }
            }
    }

    private suspend fun searchMovies(
        text: String,
        isByUser: Boolean = false,
    ): List<WireMovieSearchResult> = waits.ask("movies?$text", isByUser) { wireApi.searchMovies(text) }.movies

    private suspend fun searchTv(
        text: String,
        isByUser: Boolean = false,
    ): List<WireTvShowSearchResult> = waits.ask("shows?$text", isByUser) { wireApi.searchTv(text) }.tvShows

    private suspend fun getMovie(
        tmdbId: Int,
        isByUser: Boolean = false,
    ): WireMovie = waits.ask("movie/$tmdbId", isByUser) { wireApi.getMovie(tmdbId) }

    /** @param isCurrent whether Wire looks for new episodes first. */
    private suspend fun getTvShow(
        tmdbId: Int,
        isByUser: Boolean = false,
        isCurrent: Boolean = false,
        order: String? = null,
    ): WireTvShow = waits.ask("show/$tmdbId/${order.orEmpty()}", isByUser) { wireApi.getTvShow(tmdbId, refresh = isCurrent, order = order) }

    private suspend fun safeGetMovie(
        tmdbId: Int,
        isByUser: Boolean = false,
    ): WireMovie? = nullIfMissing { getMovie(tmdbId, isByUser) }

    private suspend fun safeGetTvShow(
        tmdbId: Int,
        isByUser: Boolean = false,
    ): WireTvShow? = nullIfMissing { getTvShow(tmdbId, isByUser) }

    private inline fun <T> nullIfMissing(load: () -> T): T? =
        try {
            load()
        } catch (e: ResponseException) {
            if (e.response.status == HttpStatusCode.NotFound) null else throw e
        }

    private suspend inline fun <T> wireCall(block: () -> T): WorkerOutcome<T> =
        try {
            WorkerOutcome.Success(block())
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.debug("Wire provider call failed", e)
            if (e is WireWaitingException) {
                WorkerOutcome.Failure.NotReady(id.value, e.retryAt.toEpochMilliseconds(), e.message.orEmpty())
            } else {
                WorkerOutcome.Failure.ProviderFailure(providerId = id.value, cause = e)
            }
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
        const val MAX_PARALLEL_RESULTS = 10
        val MAX_RESULTS_TIME = 5.seconds
    }
}
