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
import anystream.acquisition.tracking.Requester
import anystream.acquisition.wanted.EpisodeMonitoring
import anystream.acquisition.wanted.EpisodeOfShow
import anystream.acquisition.wanted.ShowChange
import anystream.acquisition.wanted.WantedItems
import anystream.acquisition.wanted.WantedStatuses
import anystream.acquisition.wanted.toChoices
import anystream.data.MetadataDbQueries
import anystream.db.ImportSourceDao
import anystream.db.LibraryDao
import anystream.db.MetadataDao
import anystream.db.MonitoringChange
import anystream.db.QualityProfileDao
import anystream.db.StoredChoices
import anystream.db.WantedEpisode
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.ImportSourceId
import anystream.models.LibraryId
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.Movie
import anystream.models.Namesake
import anystream.models.QualityProfileId
import anystream.models.Rating
import anystream.models.RemoteId
import anystream.models.TvSeason
import anystream.models.TvShow
import anystream.models.UserId
import anystream.models.WantedTitleRow
import anystream.models.WantedVersionId
import anystream.models.WantedVersionRow
import anystream.models.api.AcquisitionProblem
import anystream.models.api.AddWantedBody
import anystream.models.api.MediaLookupResponse
import anystream.models.api.MonitoringPreview
import anystream.models.api.MovieResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WANTED_VERSION_LABEL_LENGTH_MAX
import anystream.models.api.WantedKey
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedStatus
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.util.ObjectId
import anystream.util.isRemoteId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

private const val MAX_RESULTS = 20
private const val MAX_OVERVIEW_LENGTH = 500

/** Settings that can't be saved, like a version with an unknown quality profile. */
class InvalidWantedTitleException(
    message: String,
) : Exception(message)

/**
 * The movies and shows that are downloaded, also those that the server only gets to know through that. Everything that a user
 * can't see is treated as if it didn't exist.
 *
 * Throws an [AcquisitionException] when something isn't possible.
 */
@SingleIn(ServerScope::class)
@Inject
class WantedTitles(
    private val metadata: CoreMetadataService,
    private val metadataDao: MetadataDao,
    private val queries: MetadataDbQueries,
    private val wantedDao: WantedTitleDao,
    private val profileDao: QualityProfileDao,
    private val libraryDao: LibraryDao,
    private val sourceDao: ImportSourceDao,
    private val importer: TitleImporter,
    private val wantedItems: WantedItems,
    private val statuses: WantedStatuses,
    private val previews: MonitoringPreviews,
    private val showChanges: ShowChanges,
    private val clock: Clock,
) {
    /** Asks the metadata provider, which doesn't know age limits. It must not be called for users who have one. */
    suspend fun lookUp(
        text: String,
        kind: MediaKind,
        access: ContentAccess,
    ): WantedLookupResponse {
        val matches = metadata
            .search(ProviderQuery(kind, text = text))
            .getOrThrow()
            .distinctBy { it.remoteId }
            .take(MAX_RESULTS)
        val present = matches.mapNotNull { findStoredTitle(it.remoteId.canonical, access) }.associateBy { it.remoteId }
        val ids = present.values.map { it.id }
        val withFiles = metadataDao.findPlayableTitles(ids, access).map { it.id }.toSet()
        val wanted = wantedDao.findAll(ids, access).toInfos(access).associateBy { it.metadataId }
        return WantedLookupResponse(
            matches.map { match ->
                val stored = present[match.remoteId.canonical]
                val id = stored?.id
                match.toResult(stored, hasFiles = id != null && id in withFiles, wanted = id?.let(wanted::get))
            },
        )
    }

    /** The page of a title, which isn't stored for that. See [lookUp]. Null when the id isn't one of a movie or show. */
    suspend fun findPage(
        id: String,
        access: ContentAccess,
        userId: UserId?,
    ): MediaLookupResponse? {
        val remoteId = parseTitleId(id) ?: return null
        findStoredTitle(remoteId.canonical, access)
            ?.let { queries.findMediaById(it.id, access, includeLinks = true, includePlaybackStateForUser = userId) }
            ?.let { return it }
        return metadata.fetch(remoteId).getTitleOrThrow().toResponse(clock.now())
    }

    /** Has no version when nothing is wanted of the title. */
    suspend fun find(
        id: MetadataId,
        access: ContentAccess,
    ): WantedTitleInfo {
        wantedDao.find(id, access)?.let { return listOf(it).toInfos(access).single() }
        if (metadataDao.find(id, access)?.supportedKind() == null) throw titleNotFound()
        return WantedTitleInfo(id)
    }

    /** Imports a title that the server doesn't have yet. Throws an [OutdatedPreviewException] when something else would be searched. */
    suspend fun add(
        body: AddWantedBody,
        requester: Requester,
    ): WantedTitleInfo {
        val stored = findStored(body.remoteId, requester.access)
        val kind = findKind(stored, body)
        // Before the import, so that nothing is left behind when it's wrong.
        val version = body.version.toRow(kind, requester.access)
        val store: suspend (MetadataId) -> WantedTitleInfo = { id ->
            if (kind == MediaKind.TV) {
                storeShow(id, version, body, requester)
            } else {
                store(id, version, body, requester)
            }
            find(id, requester.access)
        }
        return if (stored != null) store(stored.id) else importer.import(RemoteId.parseOrThrow(body.remoteId), requester.userId, store)
    }

    /** What [add] would search, without storing anything. Asks the metadata provider about a title that the server doesn't have. */
    suspend fun previewAdding(
        body: AddWantedBody,
        requester: Requester,
    ): MonitoringPreview {
        val stored = findStored(body.remoteId, requester.access)
        val kind = findKind(stored, body)
        val version = body.version.toRow(kind, requester.access)
        val expected = when {
            stored == null -> {
                val record = metadata.fetch(RemoteId.parseOrThrow(body.remoteId)).getTitleOrThrow()
                previews.expectNew(record, version, body.rule, body.seasons)
            }

            kind == MediaKind.TV -> {
                previews.expectShows(listOf(findAddedShow(stored.id, version, body, requester).change))
            }

            else -> {
                expectAddedMovie(stored.id, version, body, requester)
            }
        }
        return previews.describe(expected)
    }

    private fun findKind(
        stored: Metadata?,
        body: AddWantedBody,
    ): MediaKind =
        when {
            stored != null -> stored.supportedKind()
            else -> parseTitleId(body.remoteId)?.kind
        } ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_SUPPORTED)

    private suspend fun findAddedShow(
        id: MetadataId,
        version: WantedVersionRow,
        body: AddWantedBody,
        requester: Requester,
    ) = showChanges.findAdded(
        showId = id,
        version = version,
        qualityProfileId = body.version.qualityProfileId,
        wish = ShowWish(body.rule, body.seasons, body.numbering, body.includesMissing),
        requester = requester,
    )

    private suspend fun storeShow(
        id: MetadataId,
        version: WantedVersionRow,
        body: AddWantedBody,
        requester: Requester,
    ) {
        val added = findAddedShow(id, version, body, requester)
        previews.check(body.expected) { previews.expectShows(listOf(added.change)) }
        showChanges.store(listOf(added))
    }

    private suspend fun expectAddedMovie(
        id: MetadataId,
        version: WantedVersionRow,
        body: AddWantedBody,
        requester: Requester,
    ): MonitoringPreviews.Expected {
        val present = wantedDao.find(id)
        val versions = present?.versions.orEmpty()
        val old = versions.filter { it.libraryId == version.libraryId }.minByOrNull { it.createdAt }
        if (old?.isMonitored == true) return MonitoringPreviews.Expected()
        val added = old?.copy(
            isMonitored = version.isMonitored,
            qualityProfileId = body.version.qualityProfileId ?: old.qualityProfileId,
        ) ?: version.copy(metadataId = id)
        val row = present?.title ?: createMovieRow(id, body, requester.userId)
        return previews.expectMovies(listOf(WantedTitle(row, versions.filter { it.id != added.id } + added))) { it.id == added.id }
    }

    private fun createMovieRow(
        id: MetadataId,
        body: AddWantedBody,
        userId: UserId?,
    ) = WantedTitleRow(metadataId = id, availability = body.availability, addedBy = userId, addedAt = clock.now())

    private suspend fun store(
        id: MetadataId,
        version: WantedVersionRow,
        body: AddWantedBody,
        requester: Requester,
    ) {
        previews.check(body.expected) { expectAddedMovie(id, version, body, requester) }
        val added = wantedDao.add(createMovieRow(id, body, requester.userId), version.copy(metadataId = id))
        if (added.id != version.id) monitorPresent(added, body, requester.access, clock.now())
        wantedItems.refresh(listOf(id))
    }

    /** A download by hand has added the version before, and nobody has decided then whether it's monitored. */
    private suspend fun monitorPresent(
        version: WantedVersionRow,
        body: AddWantedBody,
        access: ContentAccess,
        now: Instant,
    ) {
        if (version.isMonitored == true || !body.version.isMonitored) return
        val isAllVisible = wantedDao.find(version.metadataId)?.versions?.isAllVisible(access) == true
        wantedDao.changeAll(
            ids = listOf(version.id),
            titleIds = if (isAllVisible) listOf(version.metadataId) else emptyList(),
            isMonitored = true,
            qualityProfileId = body.version.qualityProfileId,
            availability = body.availability,
            now = now,
        )
    }

    /** Throws an [OutdatedPreviewException] when something else would be searched. */
    suspend fun update(
        id: MetadataId,
        body: UpdateWantedBody,
        access: ContentAccess,
    ): WantedTitleInfo {
        val change = findChange(id, body, access)
        previews.check(body.expected) { change.expect() }
        val after = change.after
        if (change.kind == MediaKind.TV) {
            // They're turned on together with their episodes.
            val versions = after.versions.map { it.copy(isMonitored = it.isMonitored == true && it.id !in change.turnedOn) }
            wantedDao.saveVersions(id, versions, clock.now())
            wantedItems.changeShows(listOf(change.show))
        } else {
            wantedDao.saveVersions(id, after.versions, clock.now())
            if (after.title != change.before.title) wantedDao.update(after.title)
            wantedItems.refresh(listOf(id))
        }
        return if (body.versions.isEmpty()) WantedTitleInfo(id) else find(id, access)
    }

    /** What [update] would search, without storing anything. */
    suspend fun previewUpdate(
        id: MetadataId,
        body: UpdateWantedBody,
        access: ContentAccess,
    ): MonitoringPreview = previews.describe(findChange(id, body, access).expect())

    /**
     * @property after with all versions, also those that the user can't see.
     * @property show the same for shows, unused for movies.
     */
    private class TitleChange(
        val kind: MediaKind,
        val before: WantedTitle,
        val after: WantedTitle,
        val show: ShowChange,
    ) {
        val turnedOn: Set<WantedVersionId> = run {
            val wereOn = before.versions
                .filter { it.isMonitored == true }
                .map { it.id }
                .toSet()
            after.versions
                .filter { it.isMonitored == true && it.id !in wereOn }
                .map { it.id }
                .toSet()
        }
    }

    private suspend fun TitleChange.expect() =
        if (kind == MediaKind.TV) previews.expectShows(listOf(show)) else previews.expectMovies(listOf(after)) { it.id in turnedOn }

    private suspend fun findChange(
        id: MetadataId,
        body: UpdateWantedBody,
        access: ContentAccess,
    ): TitleChange {
        val visible = findVisible(id, access)
        val all = wantedDao.find(id) ?: throw titleNotFound()
        val kind = metadataDao.find(id)?.supportedKind() ?: throw titleNotFound()
        val present = visible.versions.associateBy { it.id }
        val hidden = all.versions.filter { it.id !in present }
        val versions = body.versions.map { version ->
            val old = version.id?.let { present[it] ?: throw InvalidWantedTitleException("Unknown version") }
            version.toRow(kind, access, old).copy(metadataId = id)
        }
        if (versions.map { it.id }.toSet().size != versions.size) throw InvalidWantedTitleException("The same version twice")
        if (versions.isEmpty() && hidden.isEmpty()) throw InvalidWantedTitleException("No version")
        // The rest applies to the versions that the user can't see as well.
        val row = if (hidden.isEmpty()) all.title.changedBy(body, kind) else all.title
        val removesChoices = hidden.isEmpty() && !body.keepsChoices
        val after = WantedTitle(row, hidden + versions)
        val show = showChanges.createChange(all, after, MonitoringChange(removesAll = removesChoices), body.includesMissing)
        return TitleChange(kind, all, after, show)
    }

    private fun WantedTitleRow.changedBy(
        body: UpdateWantedBody,
        kind: MediaKind,
    ): WantedTitleRow {
        if (kind != MediaKind.TV) return copy(availability = body.availability)
        // Apps that don't know rules yet leave it out.
        return showChanges.changeRule(this, body.rule ?: rule).copy(numbering = body.numbering)
    }

    /** Its files and downloads stay, and versions in libraries that the user can't use. */
    suspend fun remove(
        id: MetadataId,
        access: ContentAccess,
    ) {
        findVisible(id, access)
        wantedDao.delete(id, access.libraryIds)
        wantedItems.refresh(listOf(id))
    }

    private suspend fun findVisible(
        id: MetadataId,
        access: ContentAccess,
    ): WantedTitle = wantedDao.find(id, access) ?: throw titleNotFound()

    private suspend fun List<WantedTitle>.toInfos(access: ContentAccess): List<WantedTitleInfo> {
        val isManaged = any { title -> title.versions.any { it.managedBy != null } }
        val programs = if (isManaged) sourceDao.findAll().associate { it.id to it.name } else emptyMap()
        val keys = flatMap { it.versions }.map { WantedKey(it.id, it.metadataId) }
        // Shows have one for each episode instead.
        val present = statuses.find(keys, access).mapKeys { (key, _) -> key.versionId }
        val ids = map { it.title.metadataId }
        val choices = wantedDao.findChoices(ids)
        val orders = if (choices.isEmpty()) emptyMap() else wantedDao.findAppliedOrders(choices.keys)
        val episodes = wantedDao.findEpisodes(choices.filterValues { it.episodes.isNotEmpty() }.keys).groupBy { it.showId }
        return map { title ->
            val id = title.title.metadataId
            title.toInfo(programs, present, title.describeChoices(choices[id], orders[id], episodes[id].orEmpty()))
        }
    }

    private class ShownChoices(
        val seasons: Map<Int, Boolean> = emptyMap(),
        val episodeCount: Int = 0,
        val hasOtherOrder: Boolean = false,
    )

    private fun WantedTitle.describeChoices(
        stored: StoredChoices?,
        order: String?,
        episodes: List<WantedEpisode>,
    ): ShownChoices {
        if (stored == null) return ShownChoices()
        val choices = title.toChoices(order, stored)
        val withoutEpisodes = title.toChoices(order, StoredChoices(seasons = stored.seasons))
        val seasons = stored.seasons.filter { it.episodeOrder == order.orEmpty() }
        return ShownChoices(
            seasons = seasons.associate { it.season to it.isMonitored },
            // Choosing a season stores all of its episodes, which don't differ from it.
            episodeCount = episodes.count { episode ->
                val chosen = choices.episodes[episode.id]
                val shown = EpisodeOfShow(episode.id, episode.season, episode.airsAt)
                chosen != null && chosen != EpisodeMonitoring.decide(shown, withoutEpisodes).isMonitored
            },
            hasOtherOrder = stored.seasons.isNotEmpty() && seasons.isEmpty(),
        )
    }

    private fun WantedTitle.toInfo(
        programs: Map<ImportSourceId, String>,
        statuses: Map<WantedVersionId, WantedStatus>,
        choices: ShownChoices,
    ) = WantedTitleInfo(
        metadataId = title.metadataId,
        availability = title.availability,
        rule = title.rule,
        numbering = title.numbering,
        versions = versions.map { it.toModel(programs, statuses[it.id]) },
        chosenSeasons = choices.seasons,
        chosenEpisodeCount = choices.episodeCount,
        hasOtherOrder = choices.hasOtherOrder,
        hasNamesake = title.namesake == Namesake.FOUND,
    )

    /** By its own id or that of the provider. */
    private suspend fun findStoredTitle(
        id: String,
        access: ContentAccess,
    ): Metadata? = metadataDao.find(MetadataId(id), access)

    /** Null for a title that the user may import. */
    private suspend fun findStored(
        id: String,
        access: ContentAccess,
    ): Metadata? {
        findStoredTitle(parseTitleId(id)?.canonical ?: id, access)?.let { return it }
        // What the provider says about the age isn't known here.
        if (access.maxAge != null || !MetadataId(id).isRemoteId) throw titleNotFound()
        // It can be in a library that the user doesn't see, and still be added to another one.
        return parseTitleId(id)?.let { metadataDao.findByRemoteId(it.canonical) }
    }

    /** Without the title. @param old the version that is replaced. */
    private suspend fun WantedVersion.toRow(
        kind: MediaKind,
        access: ContentAccess,
        old: WantedVersionRow? = null,
    ): WantedVersionRow {
        checkLibrary(libraryId, kind, access)
        val folderId = directoryId
        if (folderId != null && libraryDao.fetchLibraryRootDirectories(libraryId).none { it.id == folderId }) {
            throw InvalidWantedTitleException("The folder isn't one of the library")
        }
        val text = label?.trim()?.ifEmpty { null }
        if (text != null && (text.length > WANTED_VERSION_LABEL_LENGTH_MAX || text.any(Char::isISOControl))) {
            throw InvalidWantedTitleException("Invalid label")
        }
        return WantedVersionRow(
            id = old?.id ?: WantedVersionId(ObjectId.next()),
            metadataId = old?.metadataId ?: MetadataId(""),
            libraryId = libraryId,
            directoryId = folderId,
            // Only an import names it, a request could point anywhere.
            folder = old?.folder?.takeIf { old.libraryId == libraryId && old.directoryId == folderId },
            qualityProfileId = findProfile(qualityProfileId),
            label = text,
            createdAt = old?.createdAt ?: clock.now(),
            isMonitored = isMonitored,
            monitoredAt = if (isMonitored && old?.isMonitored != true) clock.now() else old?.monitoredAt,
            managedBy = old?.managedBy,
        )
    }

    private suspend fun checkLibrary(
        id: LibraryId,
        kind: MediaKind,
        access: ContentAccess,
    ) {
        val isAllowed = access.allowsLibrary(id) && libraryDao.fetchLibrary(id)?.mediaKind == kind
        if (!isAllowed) throw AcquisitionException(AcquisitionProblem.LIBRARY_NOT_ALLOWED)
    }

    private suspend fun findProfile(id: QualityProfileId?): QualityProfileId {
        val profile = if (id == null) profileDao.findDefault() else profileDao.find(id)
        return profile?.id ?: throw InvalidWantedTitleException("Unknown quality profile")
    }
}

/** Null for seasons, episodes and everything that isn't downloaded. */
private fun parseTitleId(id: String): RemoteId? =
    RemoteId.parse(id)?.takeIf { (it.kind == MediaKind.MOVIE || it.kind == MediaKind.TV) && it.extras == null }

private fun Metadata.supportedKind(): MediaKind? =
    when (mediaType) {
        MediaType.MOVIE -> MediaKind.MOVIE
        MediaType.TV_SHOW -> MediaKind.TV
        else -> null
    }

private fun ProviderMatch.toResult(
    stored: Metadata?,
    hasFiles: Boolean,
    wanted: WantedTitleInfo?,
) = WantedLookupResult(
    remoteId = remoteId.canonical,
    mediaKind = mediaKind,
    title = title,
    // Like everywhere else, while a search has the one in the main country.
    year = stored?.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year ?: firstYear ?: year,
    overview = overview?.take(MAX_OVERVIEW_LENGTH),
    posterUrl = images.firstOrNull { it.imageType == ImageType.POSTER }?.remoteUrl,
    metadataId = stored?.id,
    hasFiles = hasFiles,
    wanted = wanted,
)

/** @param programs the names of those that movies were taken over from. */
internal fun WantedVersionRow.toModel(
    programs: Map<ImportSourceId, String>,
    status: WantedStatus?,
) = WantedVersion(
    id = id,
    libraryId = libraryId,
    directoryId = directoryId,
    folder = folder,
    qualityProfileId = qualityProfileId,
    label = label,
    isMonitored = isMonitored == true,
    managedBy = managedBy?.let(programs::get),
    status = status,
)

/** Like the page of a title of the server, whose id is that of the provider. Genres and people only have ids once they are stored. */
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
                extras = toExtras(originalTitle, ratings, trailerId, images),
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
                extras = toExtras(originalTitle, ratings, trailerId, images),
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
): MediaExtras {
    fun findUrl(type: ImageType) = images.firstOrNull { it.imageType == type }?.remoteUrl
    return MediaExtras(
        originalTitle = originalTitle,
        ratings = ratings.map { Rating(it.source, it.value, it.votes) },
        trailerId = trailerId,
        posterUrl = findUrl(ImageType.POSTER),
        backdropUrl = findUrl(ImageType.BACKDROP),
    )
}
