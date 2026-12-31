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
package anystream.service.requests

import anystream.acquisition.AcquisitionException
import anystream.acquisition.download.DownloadClients
import anystream.acquisition.provider.ReleaseProviders
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.DeletedTitles
import anystream.db.LibraryDao
import anystream.db.MediaRequestDao
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.WantedTitleDao
import anystream.db.findMinimumAge
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ContentAccess
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.RequestMode
import anystream.models.RequestProblem
import anystream.models.RequestState
import anystream.models.api.AcquisitionProblem
import anystream.models.api.EpisodesOffer
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MediaRequest
import anystream.models.api.MovieResponse
import anystream.models.api.PolicyUse
import anystream.models.api.RequestOptions
import anystream.models.api.RequestTitle
import anystream.models.api.SeasonOffer
import anystream.models.api.TvShowResponse
import anystream.routes.RequestException
import anystream.service.acquisition.FoundTitle
import anystream.service.acquisition.TitleLookup
import anystream.service.acquisition.parseTitleId
import anystream.service.acquisition.policyUse
import anystream.service.acquisition.supportedKind
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val REQUESTABLE_KINDS = listOf(MediaKind.MOVIE, MediaKind.TV)

/** Of each kind. The rating of every single one has to be loaded. */
private const val MAX_RATED_RESULTS = 10
private const val MAX_PARALLEL_PAGES = 4
private const val MAX_QUERY_LENGTH = 200
private const val MAX_KEPT_SEARCHES = 200
private const val MAX_KEPT_PAGES = 500
private const val SEARCHES_PER_MINUTE = 30
private val MAX_POSTER_TIME = 3.seconds

/**
 * Finds movies and shows that users can request. What they are too young for doesn't exist for them.
 *
 * Throws a [RequestException] when the metadata provider doesn't answer, or when somebody searches too often.
 */
@SingleIn(ServerScope::class)
@Inject
class RequestLookup(
    private val titles: TitleLookup,
    private val metadataDao: MetadataDao,
    private val wantedDao: WantedTitleDao,
    private val requestDao: MediaRequestDao,
    private val libraryDao: LibraryDao,
    private val clients: DownloadClients,
    private val sites: ReleaseProviders,
    private val settings: SettingsDao,
    private val statuses: RequestStatuses,
    private val deletedTitles: DeletedTitles,
    private val clock: Clock,
) {
    /** A movie or show with what has to be known to request it. */
    class RequestableTitle(
        /** Always the one of the provider, also for titles of the server. */
        val remoteId: String,
        val mediaKind: MediaKind,
        val title: String,
        val year: Int?,
        val posterUrl: String?,
        val minAge: Int?,
        /** Set when the server has it, even when the user can't see it there. */
        val metadataId: MetadataId?,
        /** Of the regular seasons, empty for movies. */
        val episodes: List<EpisodeDate>,
        /** The order that the seasons of the [episodes] belong to, empty for the usual one. */
        val episodeOrder: String = "",
        val releasedAt: Instant? = null,
        /** Which policy it gets. Not set for a title of the server, which knows more about it. */
        val policyUse: PolicyUse? = null,
    )

    private data class SearchKey(
        val kind: MediaKind,
        val text: String,
    )

    /** What the provider says about a title. */
    private class ProviderTitle(
        val remoteId: RemoteId,
        val title: String,
        val releasedAt: Instant?,
        val year: Int?,
        val minAge: Int?,
        val page: MediaLookupResponse,
        val episodes: List<EpisodeDate>,
        val policyUse: PolicyUse,
    )

    /** Null when the provider doesn't have it. That is kept as well, so that a hidden title isn't answered faster. */
    private class KeptPage(
        val title: ProviderTitle?,
    )

    private class OfferedEpisode(
        val date: EpisodeDate,
        val isHere: Boolean,
        val isDeleted: Boolean = false,
    )

    /** A title that the user may know about. */
    private sealed interface VisibleTitle {
        /** The server has it, and the user can see it there. */
        class Stored(
            val metadata: Metadata,
            val kind: MediaKind,
        ) : VisibleTitle {
            /** Null when only its files are known. */
            val remoteId: RemoteId? = metadata.remoteId?.let(::parseTitleId)
        }

        class New(
            val title: ProviderTitle,
            /** Set when it's in a library that the user can't see. */
            val metadataId: MetadataId?,
            val minAge: Int?,
        ) : VisibleTitle
    }

    private val searches = KeptAnswers<SearchKey, List<ProviderMatch>>(MAX_KEPT_SEARCHES, 10.minutes, clock)
    private val pages = KeptAnswers<RemoteId, KeptPage>(MAX_KEPT_PAGES, 1.hours, clock)
    private val searchLimit = UserLimit(SEARCHES_PER_MINUTE, 1.minutes, clock)

    /** What the user can request at all: the server can download it, and has a library for it that the user can use. */
    suspend fun findRequestableKinds(access: ContentAccess): Set<MediaKind> {
        if (clients.findEnabled().isEmpty() || sites.findEnabled().isEmpty()) return emptySet()
        val libraries = libraryDao.fetchLibraries().filter { access.allowsLibrary(it.id) }
        return REQUESTABLE_KINDS.filterTo(LinkedHashSet()) { kind -> libraries.any { it.mediaKind == kind } }
    }

    /**
     * Movies and shows in turns.
     *
     * @param canApprove whether the user manages downloads, and can search as often as they like.
     */
    suspend fun search(
        query: String,
        requester: Requester,
        canApprove: Boolean,
    ): List<RequestTitle> {
        val access = requester.access
        val text = query
            .trim()
            .split(Regex("\\s+"))
            .joinToString(" ")
            .take(MAX_QUERY_LENGTH)
        val keys = findRequestableKinds(access).map { SearchKey(it, text.lowercase()) }
        if (text.isEmpty() || keys.isEmpty()) return emptyList()
        if (!canApprove && keys.any { it !in searches } && !searchLimit.take(requester.userId)) {
            throw RequestException(RequestProblem.TOO_MANY)
        }
        val permits = Semaphore(MAX_PARALLEL_PAGES)
        val found = coroutineScope {
            keys.map { key -> async { findMatches(key, text)?.let { findVisible(it, requester, canApprove, permits) } } }.awaitAll()
        }
        if (found.all { it == null }) throw RequestException(RequestProblem.PROVIDER_UNREACHABLE)
        return found.filterNotNull().inTurns().toRequestTitles(requester)
    }

    /** Null when the provider doesn't answer, so that the other kind is still found. */
    private suspend fun findMatches(
        key: SearchKey,
        text: String,
    ): List<ProviderMatch>? =
        try {
            searches.find(key) { titles.search(text, key.kind) }
        } catch (_: AcquisitionException) {
            null
        }

    /** The provider doesn't know age limits, and doesn't say how old users have to be. What isn't certain is left out. */
    private suspend fun findVisible(
        matches: List<ProviderMatch>,
        requester: Requester,
        canApprove: Boolean,
        permits: Semaphore,
    ): List<FoundTitle> {
        val access = requester.access
        val rated = if (access.maxAge == null) matches else matches.take(MAX_RATED_RESULTS)
        val present = titles.findPresent(rated, access)
        val hidden = if (canApprove) emptySet() else findSecret(present.filter { !it.hasFiles }.mapNotNull { it.metadataId }, requester)
        // The same order as before.
        val found = present.zip(rated) { title, match ->
            if (title.metadataId in hidden) FoundTitle(match, stored = null, hasFiles = false) else title
        }
        if (access.maxAge == null) return found
        return coroutineScope {
            found
                .map { title -> async { title.takeIf { it.metadataId != null || permits.withPermit { isAllowed(it, access) } } } }
                .awaitAll()
                .filterNotNull()
        }
    }

    /** Those that are only here because somebody else wants them, which isn't told. */
    private suspend fun findSecret(
        ids: Collection<MetadataId>,
        requester: Requester,
    ): Set<MetadataId> {
        val wanted = metadataDao.findOnlyWanted(ids)
        if (wanted.isEmpty()) return emptySet()
        return wanted - requestDao.findTitlesOf(checkNotNull(requester.userId), wanted)
    }

    private suspend fun isAllowed(
        title: FoundTitle,
        access: ContentAccess,
    ): Boolean =
        try {
            findNew(RemoteId(title.remoteId), access, isSecret = { false }) != null
        } catch (_: AcquisitionException) {
            false
        }

    private suspend fun List<FoundTitle>.toRequestTitles(requester: Requester): List<RequestTitle> {
        val rows = associate { it.remoteId to findOwn(it.remoteId, it.metadataId, requester).firstOrNull() }
        val requests = rows.values.filterNotNull().toModels(requester.access)
        return map { title ->
            RequestTitle(
                remoteId = title.remoteId,
                mediaKind = title.mediaKind,
                title = title.title,
                year = title.year,
                overview = title.overview,
                posterUrl = title.posterUrl,
                metadataId = title.metadataId,
                hasFiles = title.hasFiles,
                request = requests[rows[title.remoteId]?.id],
            )
        }
    }

    /** The page of a title that isn't in the library, or the one of the server without its files. Null when it doesn't exist. */
    suspend fun findPage(
        id: String,
        requester: Requester,
        canApprove: Boolean,
    ): MediaLookupResponse? =
        when (val title = findVisible(id, requester, canApprove)) {
            is VisibleTitle.New -> title.title.page
            is VisibleTitle.Stored -> titles.findStoredPage(title.metadata.id, requester.access, requester.userId, includeLinks = false)
            null -> null
        }

    /** @param canApprove whether the user manages downloads. */
    suspend fun findOptions(
        id: String,
        requester: Requester,
        canApprove: Boolean,
    ): RequestOptions? {
        val access = requester.access
        val title = findVisible(id, requester, canApprove) ?: return null
        val (kind, remoteId, metadataId) = when (title) {
            is VisibleTitle.New -> Triple(title.title.remoteId.kind, title.title.remoteId, null)
            is VisibleTitle.Stored -> Triple(title.kind, title.remoteId, title.metadata.id)
        }
        val episodes = when (title) {
            is VisibleTitle.New -> title.title.episodes.map { OfferedEpisode(it, isHere = false) }
            is VisibleTitle.Stored -> findEpisodes(title, access, findsDeleted = canApprove)
        }
        val own = if (remoteId == null) emptyList() else findOwn(remoteId.canonical, metadataId, requester)
        val present = own.filter { it.goesOn }
        val models = (present + own.take(1)).distinctBy { it.id }.toModels(access)
        val mode = settings.get(ServerSettings.RequestMode)
        val today = clock.now().toLocalDateTime(TimeZone.UTC).date
        val latestSeason = LatestSeason.find(episodes.map { it.date }, today)
        return RequestOptions(
            canRequest = remoteId != null &&
                kind in findRequestableKinds(access) &&
                (kind == MediaKind.MOVIE || latestSeason != null),
            needsApproval = !canApprove && mode != RequestMode.AUTOMATIC.name.lowercase(),
            latestSeason = latestSeason?.let { season ->
                // All episodes include the season as well.
                val request = present.find { it.season == season } ?: present.find { it.season == null }
                episodes.filter { it.date.season == season }.toOffer(season, today, models[request?.id])
            },
            allEpisodes = episodes.takeIf { latestSeason != null }?.let { all ->
                EpisodesOffer(
                    seasonCount = all.distinctBy { it.date.season }.size,
                    episodeCount = all.size,
                    isHere = all.all { it.isHere },
                    request = models[present.find { it.season == null }?.id],
                    deletedCount = all.count { it.isDeleted },
                )
            },
            request = models[own.firstOrNull()?.id],
            deletedCount = when {
                !canApprove || metadataId == null -> 0
                kind == MediaKind.MOVIE -> deletedTitles.find(listOf(metadataId)).size
                else -> episodes.count { it.isDeleted }
            },
        )
    }

    private fun List<OfferedEpisode>.toOffer(
        season: Int,
        today: LocalDate,
        request: MediaRequest?,
    ) = SeasonOffer(
        number = season,
        episodeCount = size,
        upcomingCount = count { !it.date.isOut(today) },
        isHere = all { it.isHere },
        request = request,
        deletedCount = count { it.isDeleted },
    )

    /**
     * Null when it doesn't exist, or when only its files are known.
     *
     * @param id the one of the provider, or of a title of the server.
     */
    suspend fun findTitle(
        id: String,
        requester: Requester,
    ): RequestableTitle? =
        when (val title = findVisible(id, requester, canApprove = true)) {
            is VisibleTitle.New -> {
                val new = title.title
                RequestableTitle(
                    remoteId = new.remoteId.canonical,
                    mediaKind = new.remoteId.kind,
                    title = new.title,
                    year = new.releasedAt?.year ?: new.year,
                    posterUrl = new.page.posterUrl,
                    minAge = title.minAge,
                    metadataId = title.metadataId,
                    episodes = new.episodes,
                    releasedAt = new.releasedAt,
                    policyUse = new.policyUse,
                )
            }

            is VisibleTitle.Stored -> {
                title.remoteId?.let { remoteId ->
                    val stored = title.metadata
                    RequestableTitle(
                        remoteId = remoteId.canonical,
                        mediaKind = title.kind,
                        title = stored.title ?: remoteId.canonical,
                        year = stored.firstAvailableAt?.year,
                        posterUrl = findPoster(remoteId),
                        minAge = stored.minAge,
                        metadataId = stored.id,
                        episodes = findEpisodes(title, requester.access).map { it.date },
                        episodeOrder = wantedDao.findAppliedOrders(listOf(stored.id))[stored.id].orEmpty(),
                        releasedAt = stored.firstAvailableAt,
                    )
                }
            }

            null -> {
                null
            }
        }

    /** Titles of the server can do without it. */
    private suspend fun findPoster(remoteId: RemoteId): String? =
        try {
            withTimeoutOrNull(MAX_POSTER_TIME) { findPage(remoteId) }?.page?.posterUrl
        } catch (_: AcquisitionException) {
            null
        }

    /** @param canApprove without it, nothing tells that somebody else wants the title. */
    private suspend fun findVisible(
        id: String,
        requester: Requester,
        canApprove: Boolean,
    ): VisibleTitle? {
        suspend fun isSecret(title: Metadata) = !canApprove && findSecret(listOf(title.id), requester).isNotEmpty()
        val remoteId = parseTitleId(id)
        titles.findStored(remoteId?.canonical ?: id, requester.access)?.takeUnless { isSecret(it) }?.let { return it.toVisible() }
        if (remoteId == null) return null
        return try {
            findNew(remoteId, requester.access, ::isSecret)
        } catch (_: AcquisitionException) {
            throw RequestException(RequestProblem.PROVIDER_UNREACHABLE)
        }
    }

    private fun Metadata.toVisible(): VisibleTitle? = supportedKind()?.let { VisibleTitle.Stored(this, it) }

    /** The provider is always asked, so that the answer about a title in a hidden library is that of any other. */
    private suspend fun findNew(
        remoteId: RemoteId,
        access: ContentAccess,
        isSecret: suspend (Metadata) -> Boolean,
    ): VisibleTitle? {
        val title = findPage(remoteId) ?: return null
        // The same title can have more than one spelling of its id.
        if (title.remoteId != remoteId) {
            titles.findStored(title.remoteId.canonical, access)?.takeUnless { isSecret(it) }?.let { return it.toVisible() }
        }
        val hidden = metadataDao.findByRemoteId(title.remoteId.canonical)
        // An administrator can have rated it differently.
        val minAge = hidden?.minAge ?: title.minAge
        return if (access.allowsAge(minAge)) VisibleTitle.New(title, hidden?.id, minAge) else null
    }

    /** Null when the provider doesn't have it. */
    private suspend fun findPage(remoteId: RemoteId): ProviderTitle? =
        pages
            .find(remoteId) {
                val record = try {
                    titles.load(remoteId)
                } catch (e: AcquisitionException) {
                    if (e.problem != AcquisitionProblem.TITLE_NOT_FOUND) throw e
                    null
                }
                KeptPage(record?.toTitle()?.takeIf { it.remoteId.kind == remoteId.kind })
            }.title

    private fun ProviderRecord.toTitle(): ProviderTitle? {
        val id = parseTitleId(remoteId.canonical) ?: return null
        val page = titles.createPage(this) ?: return null
        return when (this) {
            is ProviderRecord.Movie -> {
                ProviderTitle(
                    id,
                    title,
                    releaseDate,
                    year,
                    findMinimumAge(certification, certificationCountry),
                    page,
                    emptyList(),
                    policyUse,
                )
            }

            is ProviderRecord.TvShow -> {
                val minAge = findMinimumAge(certification, certificationCountry)
                val episodes = seasons.filter { it.seasonNumber > 0 }.flatMap { season ->
                    season.episodes.map { EpisodeDate(season.seasonNumber, it.airDate) }
                }
                ProviderTitle(id, title, firstAirDate, year = null, minAge, page, episodes, policyUse)
            }

            is ProviderRecord.TvSeason, is ProviderRecord.TvEpisode -> {
                null
            }
        }
    }

    /** Those of the regular seasons in the order that the server shows. */
    private suspend fun findEpisodes(
        title: VisibleTitle.Stored,
        access: ContentAccess,
        findsDeleted: Boolean = false,
    ): List<OfferedEpisode> {
        if (title.kind != MediaKind.TV) return emptyList()
        val id = listOf(title.metadata.id)
        val playable = requestDao.findPlayable(id, access).keys
        val episodes = wantedDao.findEpisodes(id)
        val deleted = if (findsDeleted) deletedTitles.find(episodes.map { it.id }.filterNot { it in playable }) else emptySet()
        return episodes.mapNotNull { episode ->
            val season = episode.season?.takeIf { it > 0 } ?: return@mapNotNull null
            OfferedEpisode(EpisodeDate(season, episode.airsAt), isHere = episode.id in playable, isDeleted = episode.id in deleted)
        }
    }

    /** Those of the user, the newest first. That others have asked for it as well is never told. */
    private suspend fun findOwn(
        remoteId: String,
        metadataId: MetadataId?,
        requester: Requester,
    ): List<MediaRequestRow> =
        requestDao.findByTitle(remoteId, metadataId).filter { it.userId == requester.userId && it.state != RequestState.WITHDRAWN }

    /** By their ids. */
    private suspend fun List<MediaRequestRow>.toModels(access: ContentAccess): Map<Int, MediaRequest> =
        if (isEmpty()) emptyMap() else statuses.find(this, access).associateBy { it.id }
}

/** Whether asking for the same again would only find this one, see [MediaRequestDao.create]. */
private val MediaRequestRow.goesOn: Boolean
    get() = !state.isFinal && (state != RequestState.AVAILABLE || grantedAt != null)

private val Instant.year: Int get() = toLocalDateTime(TimeZone.UTC).year

private val MediaLookupResponse.posterUrl: String?
    get() {
        val extras: MediaExtras? = when (this) {
            is MovieResponse -> extras
            is TvShowResponse -> extras
            else -> null
        }
        return extras?.posterUrl
    }

private fun <T> List<List<T>>.inTurns(): List<T> =
    (0 until (maxOfOrNull { it.size } ?: 0)).flatMap { index -> mapNotNull { it.getOrNull(index) } }
