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
import anystream.commands.WorkerOutcome
import anystream.data.MetadataDbQueries
import anystream.db.LibraryDao
import anystream.db.MetadataDao
import anystream.db.QualityProfileDao
import anystream.db.WantedTitle
import anystream.db.WantedTitleDao
import anystream.di.ServerScope
import anystream.library.LibraryCoordinator
import anystream.metadata.core.CoreMetadataService
import anystream.metadata.core.MetadataMutation
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderMatch
import anystream.metadata.core.api.ProviderQuery
import anystream.metadata.core.api.ProviderRating
import anystream.metadata.core.api.ProviderRecord
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaExtras
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.MetadataTarget
import anystream.models.Movie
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
import anystream.models.api.MovieResponse
import anystream.models.api.TvShowResponse
import anystream.models.api.UpdateWantedBody
import anystream.models.api.WANTED_VERSION_LABEL_LENGTH_MAX
import anystream.models.api.WantedLookupResponse
import anystream.models.api.WantedLookupResult
import anystream.models.api.WantedTitleInfo
import anystream.models.api.WantedVersion
import anystream.util.ObjectId
import anystream.util.isRemoteId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import io.ktor.client.plugins.ResponseException
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.SerializationException
import org.slf4j.LoggerFactory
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
    private val coordinator: LibraryCoordinator,
    private val clock: Clock,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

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
        val wanted = wantedDao.findAll(ids, access).associateBy { it.title.metadataId }
        return WantedLookupResponse(
            matches.map { match ->
                val stored = present[match.remoteId.canonical]
                val id = stored?.id
                match.toResult(stored, hasFiles = id != null && id in withFiles, wanted = id?.let(wanted::get)?.toInfo())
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
        wantedDao.find(id, access)?.let { return it.toInfo() }
        if (metadataDao.find(id, access)?.supportedKind() == null) throw titleNotFound()
        return WantedTitleInfo(id)
    }

    /** Imports a title that the server doesn't have yet. */
    suspend fun add(
        body: AddWantedBody,
        access: ContentAccess,
        userId: UserId?,
    ): WantedTitleInfo {
        val stored = findStored(body.remoteId, access)
        val kind = when {
            stored != null -> stored.supportedKind()
            else -> parseTitleId(body.remoteId)?.kind
        } ?: throw AcquisitionException(AcquisitionProblem.TITLE_NOT_SUPPORTED)
        // Before the import, so that nothing is left behind when it's wrong.
        val version = body.version.toRow(kind, access)
        val id = stored?.id ?: import(RemoteId.parseOrThrow(body.remoteId), access, userId)
        val now = clock.now()
        val title = WantedTitleRow(
            metadataId = id,
            isMonitored = body.isMonitored,
            availability = body.availability.takeIf { kind == MediaKind.MOVIE },
            rule = body.rule.takeIf { kind == MediaKind.TV },
            ruleSetAt = now.takeIf { kind == MediaKind.TV && body.rule != null },
            numbering = body.numbering.takeIf { kind == MediaKind.TV },
            addedBy = userId,
            addedAt = now,
        )
        wantedDao.add(title, version.copy(metadataId = id))
        return find(id, access)
    }

    suspend fun update(
        id: MetadataId,
        body: UpdateWantedBody,
        access: ContentAccess,
    ): WantedTitleInfo {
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
        wantedDao.saveVersions(id, hidden + versions)
        // They apply to the versions that the user can't see as well.
        if (hidden.isEmpty()) wantedDao.update(all.title.changedBy(body, kind))
        return if (versions.isEmpty()) WantedTitleInfo(id) else find(id, access)
    }

    private fun WantedTitleRow.changedBy(
        body: UpdateWantedBody,
        kind: MediaKind,
    ): WantedTitleRow {
        val newRule = body.rule.takeIf { kind == MediaKind.TV }
        return copy(
            isMonitored = body.isMonitored,
            availability = body.availability.takeIf { kind == MediaKind.MOVIE },
            rule = newRule,
            ruleSetAt = if (newRule == rule) ruleSetAt else newRule?.let { clock.now() },
            numbering = body.numbering.takeIf { kind == MediaKind.TV },
        )
    }

    /** Its files and downloads stay, and versions in libraries that the user can't use. */
    suspend fun remove(
        id: MetadataId,
        access: ContentAccess,
    ) {
        findVisible(id, access)
        wantedDao.delete(id, access.libraryIds)
    }

    private suspend fun findVisible(
        id: MetadataId,
        access: ContentAccess,
    ): WantedTitle = wantedDao.find(id, access) ?: throw titleNotFound()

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

    private suspend fun import(
        remoteId: RemoteId,
        access: ContentAccess,
        userId: UserId?,
    ): MetadataId {
        check(access.maxAge == null)
        val mutation = metadata.import(remoteId).getTitleOrThrow()
        val target = when (mutation) {
            is MetadataMutation.Movie -> MetadataTarget.Movie(mutation.metadataId).takeIf { mutation.inserted }
            is MetadataMutation.TvShow -> MetadataTarget.Show(mutation.metadataId).takeIf { mutation.inserted }
        }
        if (target != null) {
            try {
                coordinator.refetchImages(target, userId)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                logger.warn("Couldn't load the pictures of {}", remoteId, e)
            }
        }
        return mutation.metadataId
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

    private fun <T> WorkerOutcome<T>.getTitleOrThrow(): T {
        if (this is WorkerOutcome.Failure && saysTitleIsMissing) throw titleNotFound()
        return getOrThrow()
    }

    private fun <T> WorkerOutcome<T>.getOrThrow(): T =
        when (this) {
            is WorkerOutcome.Success -> {
                value
            }

            is WorkerOutcome.Failure -> {
                logger.info("The metadata provider didn't answer: {}", this::class.simpleName)
                throw AcquisitionException(AcquisitionProblem.PROVIDER_UNREACHABLE)
            }
        }
}

private fun titleNotFound() = AcquisitionException(AcquisitionProblem.TITLE_NOT_FOUND)

/** The provider could be asked and doesn't have it, or nobody knows this kind of id. */
private val WorkerOutcome.Failure.saysTitleIsMissing: Boolean
    get() = when (this) {
        is WorkerOutcome.Failure.ProviderFailure -> {
            val cause = cause
            // An unreadable answer is an illegal argument as well.
            (cause is ResponseException && cause.response.status == HttpStatusCode.NotFound) ||
                (cause is IllegalArgumentException && cause !is SerializationException) ||
                // No provider has this name.
                cause is NoSuchElementException
        }

        is WorkerOutcome.Failure.ParserFailure, WorkerOutcome.Failure.UnsupportedMediaKind -> {
            true
        }

        else -> {
            false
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
    // Everything else shows the year of the first release, while a search has the one in the main country.
    year = stored?.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.year ?: year,
    overview = overview?.take(MAX_OVERVIEW_LENGTH),
    posterUrl = images.firstOrNull { it.imageType == ImageType.POSTER }?.remoteUrl,
    metadataId = stored?.id,
    hasFiles = hasFiles,
    wanted = wanted,
)

private fun WantedTitle.toInfo() =
    WantedTitleInfo(
        metadataId = title.metadataId,
        isMonitored = title.isMonitored,
        availability = title.availability,
        rule = title.rule,
        numbering = title.numbering,
        versions = versions.map { version ->
            WantedVersion(
                id = version.id,
                libraryId = version.libraryId,
                directoryId = version.directoryId,
                folder = version.folder,
                qualityProfileId = version.qualityProfileId,
                label = version.label,
            )
        },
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
