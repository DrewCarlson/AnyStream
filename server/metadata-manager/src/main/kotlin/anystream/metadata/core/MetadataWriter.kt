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
package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.FILE_PROVIDER
import anystream.db.TitleCastDao
import anystream.db.TitleReleaseDateDao
import anystream.db.TitleSearchDao
import anystream.db.findMinimumAge
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.METADATA_RETRY
import anystream.db.tables.references.SHOW_ORDER
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderCast
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderRecord
import anystream.metadata.nfo.NfoTitle
import anystream.metadata.nfo.findNfoTitles
import anystream.metadata.nfo.hasCast
import anystream.metadata.nfo.withNfo
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.RemoteId
import anystream.models.TitleReleaseDateRow
import anystream.models.api.MediaField
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.coalesce
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Result of a single [ProviderRecord] persistence call.
 */
sealed interface MetadataMutation {
    val metadataId: MetadataId
    val revision: Int
    val pendingImages: List<PendingImageDownload>

    data class Movie(
        override val metadataId: MetadataId,
        override val revision: Int,
        val inserted: Boolean,
        override val pendingImages: List<PendingImageDownload>,
    ) : MetadataMutation

    data class TvShow(
        override val metadataId: MetadataId,
        override val revision: Int,
        val inserted: Boolean,
        val seasonIds: List<MetadataId>,
        val episodeIds: List<MetadataId>,
        val newEpisodeIds: List<MetadataId>,
        override val pendingImages: List<PendingImageDownload>,
    ) : MetadataMutation
}

/**
 * A queued image fetch the metadata-manager core could not perform inline.
 */
@Serializable
data class PendingImageDownload(
    val metadataId: MetadataId,
    val source: ProviderImageSource,
)

/**
 * Owns all DB writes for a [ProviderRecord]. Providers stay pure DTO sources.
 *
 * See plan §2.6.
 */
@SingleIn(ServerScope::class)
@Inject
class MetadataWriter(
    private val db: DSLContext,
    private val refreshCadence: RefreshCadence,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    // Both add tags, which must not be added twice.
    private val tagMutex = Mutex()
    internal val titleLocks = TitleLocks()
    internal val creditsWriter = MetadataCreditsWriter(db, tagMutex)
    internal val extrasWriter = MetadataExtrasWriter(db, tagMutex)
    private val orderWriter = ShowOrderWriter(db)
    private val releaseDateDao = TitleReleaseDateDao(db)
    private val searchDao = TitleSearchDao(db)
    private val castDao = TitleCastDao(db)

    /** The order that the show [remoteId], or the one of this season, is meant to have. Null for the default one and unknown titles. */
    suspend fun findOrder(remoteId: RemoteId): String? =
        db
            .select(SHOW_ORDER.DISPLAY_ORDER)
            .from(SHOW_ORDER)
            .join(METADATA)
            .on(SHOW_ORDER.METADATA_ID.eq(coalesce(METADATA.ROOT_ID, METADATA.ID)))
            .where(METADATA.REMOTE_ID.eq(remoteId.canonical))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    suspend fun write(
        record: ProviderRecord,
        providerId: ProviderId,
    ): WorkerOutcome<MetadataMutation> =
        try {
            val written = when (record) {
                is ProviderRecord.Movie -> titleLocks.withLock(record.remoteId.canonical) { writeMovie(record, providerId) }
                is ProviderRecord.TvShow -> writeTvShow(record, providerId)
                is ProviderRecord.TvSeason -> error("Season-only writes are not supported in Step 6")
                is ProviderRecord.TvEpisode -> error("Episode-only writes are not supported in Step 6")
            }
            requestCast(written.metadataId)
            WorkerOutcome.Success(written)
        } catch (e: Throwable) {
            currentCoroutineContext().ensureActive()
            logger.warn("MetadataWriter failure on ${record.remoteId}", e)
            WorkerOutcome.Failure.DatabaseFailure(cause = e)
        }

    /** The title is saved already, so it doesn't fail because of this. */
    private suspend fun requestCast(id: MetadataId) {
        try {
            if (searchDao.isAnime(id)) castDao.request(id)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            logger.warn("The voice actors of {} aren't requested", id, e)
        }
    }

    /** Only anime have them, unless an NFO file says who plays in it. What the provider says about it has to be saved before. */
    private suspend fun canHaveVoices(
        id: MetadataId,
        nfo: NfoTitle?,
    ): Boolean = nfo?.hasCast != true && searchDao.isAnime(id)

    /**
     * Saves the voice actors of the title [id] when it can have some.
     *
     * @return whether its cast is another one now.
     */
    internal suspend fun writeCast(
        remoteId: RemoteId,
        id: MetadataId,
        cast: ProviderCast,
    ): Boolean =
        titleLocks.withLock(remoteId.canonical) {
            canHaveVoices(id, db.findNfoTitles(id)[id]) && creditsWriter.replaceCast(id, cast)
        }

    /** A title can be saved before the provider has its images or episodes. */
    private suspend fun nextRefresh(
        record: ProviderRecord,
        isComplete: Boolean,
        now: Instant,
        awaitedDates: List<TitleReleaseDateRow>? = null,
    ): Long {
        val next = refreshCadence.computeNextRefreshAt(record, now, awaitedDates)
        return (if (isComplete) next else minOf(next, now + INCOMPLETE_AGAIN_AFTER)).toEpochMilliseconds()
    }

    // ---- Movie --------------------------------------------------------------

    private suspend fun writeMovie(
        provided: ProviderRecord.Movie,
        providerId: ProviderId,
    ): MetadataMutation.Movie {
        val remoteIdString = provided.remoteId.canonical
        val provisionalId = resolveOrAllocateId(remoteIdString)
        val now = Clock.System.now()
        val existingRevision = currentRevisionByRemoteId(remoteIdString)
        val nextRevision = (existingRevision ?: 0) + 1
        val inserted = existingRevision == null
        // What a person writes about the movie doesn't say when it can be found.
        val dates = provided.toDateRows(provisionalId)
        val awaitedDates = dates.takeIf { releaseDateDao.isAwaited(provisionalId) }
        val attempts = findAttempts(provisionalId)
        val retry = if (provided.isOldRecord) findRetry(attempts) else null
        val usualRefreshAt = nextRefresh(provided, isComplete = provided.images.isNotEmpty(), now, awaitedDates)
        val nextRefreshAt = retry?.let { minOf(usualRefreshAt, (now + it).toEpochMilliseconds()) } ?: usualRefreshAt
        val locked = db.findLockedFields(provisionalId)
        val nfo = db.findNfoTitles(provisionalId)[provisionalId]
        val record = provided.withNfo(nfo)

        val metadataId = upsertMetadataRow(
            id = provisionalId,
            remoteId = remoteIdString,
            parentId = null,
            rootId = null,
            title = record.title,
            overview = record.overview ?: "",
            tmdbId = record.tmdbId,
            imdbId = record.imdbId,
            firstAvailableAt = record.releaseDate,
            runtime = record.runtime,
            tmdbRating = record.tmdbRating,
            contentRating = record.certification,
            contentRatingCountry = record.certificationCountry,
            mediaType = MediaType.MOVIE,
            mediaKind = MediaKind.MOVIE,
            providerId = providerId,
            revision = nextRevision,
            now = now,
            nextRefreshAt = nextRefreshAt,
            locked = locked,
        )
        if (retry != null) saveAttempts(metadataId, attempts + 1)

        writeFieldSources(
            metadataId = metadataId,
            providerId = providerId,
            revision = nextRevision,
            updatedAt = now,
            fields = movieScalarFields(record),
        )

        extrasWriter.replace(metadataId, record, dates.map { it.copy(metadataId = metadataId) }, locked[metadataId].orEmpty(), now)
        creditsWriter.replace(metadataId, record.credits, keepsVoices = canHaveVoices(metadataId, nfo))

        val pending = record.images.distinctBy { it.imageType }.map { source ->
            PendingImageDownload(
                metadataId = metadataId,
                source = source,
            )
        }
        return MetadataMutation.Movie(
            metadataId = metadataId,
            revision = nextRevision,
            inserted = inserted,
            pendingImages = pending,
        )
    }

    // ---- TV -----------------------------------------------------------------

    private suspend fun writeTvShow(
        record: ProviderRecord.TvShow,
        providerId: ProviderId,
    ): MetadataMutation.TvShow {
        val titleId = record.remoteId.canonical
        val now = Clock.System.now()
        val show = titleLocks.withLock(titleId) { writeShow(record, providerId, now) }
        val arranged = titleLocks.withLock(titleId) { orderWriter.arrange(record, show.metadataId, providerId, now) }
        // An edit doesn't have to wait for all seasons.
        val seasons = arranged.seasons.map { season ->
            titleLocks.withLock(titleId) { writeSeason(season, show.metadataId, providerId, now, season.remoteId in arranged.keptSeasons) }
        }
        return show.copy(
            seasonIds = seasons.map { it.id },
            episodeIds = seasons.flatMap { it.episodeIds },
            newEpisodeIds = seasons.flatMap { it.newEpisodeIds },
            pendingImages = show.pendingImages + seasons.flatMap { it.pendingImages },
        )
    }

    /** How often the title came as an old record. */
    private suspend fun findAttempts(id: MetadataId): Int =
        db
            .select(METADATA_RETRY.ATTEMPTS)
            .from(METADATA_RETRY)
            .where(METADATA_RETRY.METADATA_ID.eq(id))
            .awaitFirstOrNull()
            ?.value1() ?: 0

    private suspend fun saveAttempts(
        id: MetadataId,
        attempts: Int,
    ) {
        db
            .insertInto(METADATA_RETRY)
            .set(METADATA_RETRY.METADATA_ID, id)
            .set(METADATA_RETRY.ATTEMPTS, attempts)
            .onConflict(METADATA_RETRY.METADATA_ID)
            .doUpdate()
            .set(METADATA_RETRY.ATTEMPTS, attempts)
            .awaitFirstOrNull()
    }

    /** Without its seasons. */
    private suspend fun writeShow(
        provided: ProviderRecord.TvShow,
        providerId: ProviderId,
        now: Instant,
    ): MetadataMutation.TvShow {
        val showRemote = provided.remoteId.canonical
        val provisionalShowId = resolveOrAllocateId(showRemote)
        val existingRevision = currentRevisionByRemoteId(showRemote)
        val nextRevision = (existingRevision ?: 0) + 1
        val inserted = existingRevision == null
        val hasEpisodes = provided.seasons.any { it.episodes.isNotEmpty() }
        val attempts = findAttempts(provisionalShowId)
        val retry = if (provided.isOldRecord) findRetry(attempts) else null
        val usualRefreshAt = nextRefresh(provided, isComplete = hasEpisodes && provided.images.isNotEmpty(), now)
        val nextRefreshAt = retry?.let { minOf(usualRefreshAt, (now + it).toEpochMilliseconds()) } ?: usualRefreshAt
        val locked = db.findLockedFields(provisionalShowId)
        val nfo = db.findNfoTitles(provisionalShowId)[provisionalShowId]
        val record = provided.withNfo(nfo)

        val showId = upsertMetadataRow(
            id = provisionalShowId,
            remoteId = showRemote,
            parentId = null,
            rootId = null,
            title = record.title,
            overview = record.overview ?: "",
            tmdbId = record.tmdbId,
            imdbId = record.imdbId,
            firstAvailableAt = record.firstAirDate,
            mediaType = MediaType.TV_SHOW,
            mediaKind = MediaKind.TV,
            tmdbRating = record.tmdbRating,
            contentRating = record.certification,
            contentRatingCountry = record.certificationCountry,
            providerId = providerId,
            revision = nextRevision,
            now = now,
            nextRefreshAt = nextRefreshAt,
            locked = locked,
        )
        if (retry != null) saveAttempts(showId, attempts + 1)
        writeFieldSources(
            metadataId = showId,
            providerId = providerId,
            revision = nextRevision,
            updatedAt = now,
            fields = mapOf(
                "title" to record.title,
                "original_title" to record.originalTitle,
                "overview" to record.overview,
                "trailer_id" to record.validTrailerId,
                "show_status" to parseShowStatus(record.status)?.name,
                "network" to record.networks.firstOrNull()?.name,
                "release_date" to record.firstAirDate?.toString(),
                "imdb_id" to record.imdbId,
                "tmdb_rating" to record.tmdbRating?.toString(),
                "content_rating" to record.certification,
            ),
        )

        extrasWriter.replace(showId, record, locked[showId].orEmpty())
        creditsWriter.replace(showId, record.credits, keepsVoices = canHaveVoices(showId, nfo))

        return MetadataMutation.TvShow(
            metadataId = showId,
            revision = nextRevision,
            inserted = inserted,
            seasonIds = emptyList(),
            episodeIds = emptyList(),
            newEpisodeIds = emptyList(),
            pendingImages = record.images.distinctBy { it.imageType }.map { PendingImageDownload(showId, it) },
        )
    }

    private class WrittenSeason(
        val id: MetadataId,
        val episodeIds: List<MetadataId>,
        val newEpisodeIds: List<MetadataId>,
        val pendingImages: List<PendingImageDownload>,
    )

    /** @param isKept whether only its episodes are written, because the provider has another season with this number now. */
    private suspend fun writeSeason(
        provided: ProviderRecord.TvSeason,
        showId: MetadataId,
        providerId: ProviderId,
        now: Instant,
        isKept: Boolean,
    ): WrittenSeason {
        val episodeIds = mutableListOf<MetadataId>()
        val newEpisodeIds = mutableListOf<MetadataId>()
        val pending = mutableListOf<PendingImageDownload>()
        val seasonRemote = provided.remoteId.canonical
        adoptEpisodesOfFiles(provided, showId)
        val provisionalSeasonId = resolveOrAllocateId(seasonRemote)
        val seasonExisting = currentRevisionByRemoteId(seasonRemote)
        val seasonRevision = (seasonExisting ?: 0) + 1
        val locked = db.findLockedFields(provisionalSeasonId)
        val nfoTitles = db.findNfoTitles(provisionalSeasonId)
        val season = provided.withNfo(nfoTitles[provisionalSeasonId])
        val seasonId = if (isKept) {
            provisionalSeasonId
        } else {
            upsertMetadataRow(
                id = provisionalSeasonId,
                remoteId = seasonRemote,
                parentId = showId,
                rootId = showId,
                title = season.title ?: if (season.seasonNumber == 0) "Specials" else "Season ${season.seasonNumber}",
                overview = season.overview ?: "",
                tmdbId = season.tmdbId,
                firstAvailableAt = season.airDate,
                index = season.seasonNumber,
                mediaType = MediaType.TV_SEASON,
                mediaKind = MediaKind.TV,
                providerId = providerId,
                revision = seasonRevision,
                now = now,
                locked = locked,
            )
        }
        season.images.distinctBy { it.imageType }.forEach { src ->
            pending += PendingImageDownload(seasonId, src)
        }
        for (providedEpisode in season.episodes) {
            val episodeRemote = providedEpisode.remoteId.canonical
            val provisionalEpisodeId = resolveOrAllocateId(episodeRemote)
            val episode = providedEpisode.withNfo(nfoTitles[provisionalEpisodeId])
            val episodeExisting = currentRevisionByRemoteId(episodeRemote)
            val episodeRevision = (episodeExisting ?: 0) + 1
            val episodeId = upsertMetadataRow(
                id = provisionalEpisodeId,
                remoteId = episodeRemote,
                parentId = seasonId,
                rootId = showId,
                title = episode.title,
                overview = episode.overview ?: "",
                tmdbId = episode.tmdbId,
                firstAvailableAt = episode.airDate,
                index = episode.episodeNumber,
                parentIndex = episode.seasonNumber,
                runtime = episode.runtime,
                tmdbRating = episode.tmdbRating,
                mediaType = MediaType.TV_EPISODE,
                mediaKind = MediaKind.TV,
                providerId = providerId,
                revision = episodeRevision,
                now = now,
                locked = locked,
            )
            creditsWriter.replace(episodeId, episode.credits)
            episodeIds += episodeId
            if (episodeExisting == null) newEpisodeIds += episodeId
            episode.images.distinctBy { it.imageType }.forEach { src ->
                pending += PendingImageDownload(episodeId, src)
            }
        }
        return WrittenSeason(seasonId, episodeIds, newEpisodeIds, pending)
    }

    /** The order that the show is stored in, null for the default one. */
    private suspend fun findAppliedOrder(showId: MetadataId): String? =
        db
            .select(SHOW_ORDER.APPLIED_ORDER)
            .from(SHOW_ORDER)
            .where(SHOW_ORDER.METADATA_ID.eq(showId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /**
     * Seasons and episodes that were only known from the names of files get the ids of the provider, so that the files and
     * what was watched stay with them.
     */
    private suspend fun adoptEpisodesOfFiles(
        season: ProviderRecord.TvSeason,
        showId: MetadataId,
    ) {
        val number = season.seasonNumber
        val local = db
            .select(METADATA.ID, METADATA.MEDIA_TYPE, METADATA.INDEX, METADATA.TITLE)
            .from(METADATA)
            .where(METADATA.ROOT_ID.eq(showId), METADATA.PROVIDER_ID.eq(FILE_PROVIDER), METADATA.REMOTE_ID.isNull)
            .and(
                METADATA.PARENT_INDEX
                    .eq(number)
                    .or(METADATA.MEDIA_TYPE.eq(MediaType.TV_SEASON).and(METADATA.INDEX.eq(number))),
            ).fetchAsync()
            .await()

        suspend fun adopt(
            id: MetadataId?,
            remoteId: RemoteId,
        ) {
            if (id == null || currentRevisionByRemoteId(remoteId.canonical) != null) return
            db
                .update(METADATA)
                .set(METADATA.REMOTE_ID, remoteId.canonical)
                .where(METADATA.ID.eq(id))
                .awaitFirstOrNull()
        }
        // The show has its other episodes behind the last season of an order, where the number of a file means nothing.
        val needsTitle = findAppliedOrder(showId) != null
        for ((id, type, index, title) in local) {
            if (type == MediaType.TV_SEASON) {
                adopt(id, season.remoteId)
                continue
            }
            val key = episodeTitleKey(title)
            season.episodes
                .firstOrNull { it.episodeNumber == index }
                ?.takeIf { key == null || (episodeTitleKey(it.title) ?: key) == key }
                ?.takeIf { !needsTitle || (key != null && episodeTitleKey(it.title) == key) }
                ?.let { adopt(id, it.remoteId) }
        }
    }

    // ---- helpers ------------------------------------------------------------

    private suspend fun upsertMetadataRow(
        id: MetadataId,
        remoteId: String,
        parentId: MetadataId?,
        rootId: MetadataId?,
        title: String,
        overview: String,
        tmdbId: Int?,
        imdbId: String? = null,
        firstAvailableAt: Instant?,
        index: Int? = null,
        parentIndex: Int? = null,
        runtime: Duration? = null,
        tmdbRating: Int? = null,
        contentRating: String? = null,
        contentRatingCountry: String? = null,
        mediaType: MediaType,
        mediaKind: MediaKind,
        providerId: ProviderId,
        revision: Int,
        now: Instant,
        /** Null for seasons and episodes, which are refreshed with their show. */
        nextRefreshAt: Long? = null,
        /** By the id of their title. */
        locked: Map<MetadataId, Set<MediaField>>,
    ): MetadataId {
        // Find-then-update / insert-new, keyed on `remote_id`. Two callers
        // racing the same record may both reach the INSERT branch; the
        // catch falls back to UPDATE so concurrent writers converge.
        val existing = db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.REMOTE_ID.eq(remoteId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
        if (existing != null) {
            updateRow(
                existing,
                locked[existing].orEmpty(),
                parentId,
                rootId,
                title,
                overview,
                tmdbId,
                imdbId,
                firstAvailableAt,
                index,
                parentIndex,
                runtime,
                tmdbRating,
                contentRating,
                contentRatingCountry,
                mediaType,
                mediaKind,
                providerId,
                revision,
                now,
                nextRefreshAt,
            )
            return existing
        }
        return try {
            insertRow(
                id,
                remoteId,
                parentId,
                rootId,
                title,
                overview,
                tmdbId,
                imdbId,
                firstAvailableAt,
                index,
                parentIndex,
                runtime,
                tmdbRating,
                contentRating,
                contentRatingCountry,
                mediaType,
                mediaKind,
                providerId,
                revision,
                now,
                nextRefreshAt,
            )
            id
        } catch (e: org.jooq.exception.IntegrityConstraintViolationException) {
            // Lost a race on UNIQUE(remote_id). The winner's row is now in
            // the DB; pick up its id and apply our update.
            val winner = db
                .select(METADATA.ID)
                .from(METADATA)
                .where(METADATA.REMOTE_ID.eq(remoteId))
                .fetchAsync()
                .await()
                .firstOrNull()
                ?.value1()
                ?: throw e
            updateRow(
                winner,
                locked[winner].orEmpty(),
                parentId,
                rootId,
                title,
                overview,
                tmdbId,
                imdbId,
                firstAvailableAt,
                index,
                parentIndex,
                runtime,
                tmdbRating,
                contentRating,
                contentRatingCountry,
                mediaType,
                mediaKind,
                providerId,
                revision,
                now,
                nextRefreshAt,
            )
            winner
        }
    }

    private suspend fun insertRow(
        id: MetadataId,
        remoteId: String,
        parentId: MetadataId?,
        rootId: MetadataId?,
        title: String,
        overview: String,
        tmdbId: Int?,
        imdbId: String?,
        firstAvailableAt: Instant?,
        index: Int?,
        parentIndex: Int?,
        runtime: Duration?,
        tmdbRating: Int?,
        contentRating: String?,
        contentRatingCountry: String?,
        mediaType: MediaType,
        mediaKind: MediaKind,
        providerId: ProviderId,
        revision: Int,
        now: Instant,
        nextRefreshAt: Long?,
    ) {
        db
            .insertInto(METADATA)
            .set(METADATA.ID, id)
            .set(METADATA.REMOTE_ID, remoteId)
            .set(METADATA.PARENT_ID, parentId)
            .set(METADATA.ROOT_ID, rootId)
            .set(METADATA.TITLE, title)
            .set(METADATA.OVERVIEW, overview)
            .set(METADATA.TMDB_ID, tmdbId)
            .set(METADATA.IMDB_ID, imdbId)
            .set(METADATA.FIRST_AVAILABLE_AT, firstAvailableAt)
            .set(METADATA.INDEX, index)
            .set(METADATA.PARENT_INDEX, parentIndex)
            .set(METADATA.RUNTIME, runtime)
            .set(METADATA.TMDB_RATING, tmdbRating)
            .set(METADATA.CONTENT_RATING, contentRating)
            .set(METADATA.CONTENT_RATING_COUNTRY, contentRatingCountry)
            .set(METADATA.MIN_AGE, findMinimumAge(contentRating, contentRatingCountry))
            .set(METADATA.CREATED_AT, now)
            .set(METADATA.UPDATED_AT, now)
            .set(METADATA.MEDIA_KIND, mediaKind)
            .set(METADATA.MEDIA_TYPE, mediaType)
            .set(METADATA.METADATA_REVISION, revision)
            .set(METADATA.PROVIDER_ID, providerId.value)
            .set(METADATA.LAST_REFRESHED_AT, epochSeconds(now))
            .set(METADATA.NEXT_REFRESH_AT, nextRefreshAt)
            .awaitFirstOrNull()
    }

    private suspend fun updateRow(
        id: MetadataId,
        locked: Set<MediaField>,
        parentId: MetadataId?,
        rootId: MetadataId?,
        title: String,
        overview: String,
        tmdbId: Int?,
        imdbId: String?,
        firstAvailableAt: Instant?,
        index: Int?,
        parentIndex: Int?,
        runtime: Duration?,
        tmdbRating: Int?,
        contentRating: String?,
        contentRatingCountry: String?,
        mediaType: MediaType,
        mediaKind: MediaKind,
        providerId: ProviderId,
        revision: Int,
        now: Instant,
        nextRefreshAt: Long?,
    ) {
        db
            .update(METADATA)
            .set(METADATA.PARENT_ID, parentId)
            .set(METADATA.ROOT_ID, rootId)
            .set(METADATA.TMDB_ID, tmdbId)
            .set(METADATA.IMDB_ID, imdbId)
            .set(METADATA.INDEX, index)
            .set(METADATA.PARENT_INDEX, parentIndex)
            .set(METADATA.RUNTIME, runtime)
            .set(METADATA.TMDB_RATING, tmdbRating)
            .set(METADATA.UPDATED_AT, now)
            .set(METADATA.MEDIA_KIND, mediaKind)
            .set(METADATA.MEDIA_TYPE, mediaType)
            .set(METADATA.METADATA_REVISION, revision)
            .set(METADATA.PROVIDER_ID, providerId.value)
            .set(METADATA.LAST_REFRESHED_AT, epochSeconds(now))
            .set(METADATA.NEXT_REFRESH_AT, nextRefreshAt)
            .set(
                buildMap<Field<*>, Any?> {
                    if (MediaField.TITLE !in locked) this[METADATA.TITLE] = title
                    if (MediaField.OVERVIEW !in locked) this[METADATA.OVERVIEW] = overview
                    if (MediaField.RELEASE_DATE !in locked) this[METADATA.FIRST_AVAILABLE_AT] = firstAvailableAt
                    if (MediaField.CONTENT_RATING !in locked) {
                        this[METADATA.CONTENT_RATING] = contentRating
                        this[METADATA.CONTENT_RATING_COUNTRY] = contentRatingCountry
                        this[METADATA.MIN_AGE] = findMinimumAge(contentRating, contentRatingCountry)
                    }
                },
            ).where(METADATA.ID.eq(id))
            .awaitFirstOrNull()
        db.updateProviderValues(
            id,
            locked,
            mapOf(
                MediaField.TITLE to title,
                MediaField.OVERVIEW to overview,
                MediaField.RELEASE_DATE to firstAvailableAt?.toString(),
                MediaField.CONTENT_RATING to ContentRating(contentRating, contentRatingCountry).encode(),
            ),
        )
    }

    private suspend fun resolveOrAllocateId(remoteId: String): MetadataId {
        val existing = db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.REMOTE_ID.eq(remoteId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
        return existing ?: MetadataId(ObjectId.next())
    }

    private suspend fun currentRevisionByRemoteId(remoteId: String): Int? {
        val row = db
            .select(METADATA.METADATA_REVISION)
            .from(METADATA)
            .where(METADATA.REMOTE_ID.eq(remoteId))
            .fetchAsync()
            .await()
            .firstOrNull() ?: return null
        return row.value1()
    }

    private suspend fun writeFieldSources(
        metadataId: MetadataId,
        providerId: ProviderId,
        revision: Int,
        updatedAt: Instant,
        fields: Map<String, String?>,
    ) {
        val nonNull = fields.filterValues { !it.isNullOrEmpty() }.keys
        if (nonNull.isEmpty()) return
        val ts = epochSeconds(updatedAt)
        for (fieldName in nonNull) {
            db
                .insertInto(METADATA_FIELD_SOURCE)
                .set(METADATA_FIELD_SOURCE.METADATA_ID, metadataId)
                .set(METADATA_FIELD_SOURCE.FIELD_NAME, fieldName)
                .set(METADATA_FIELD_SOURCE.PROVIDER_ID, providerId.value)
                .set(METADATA_FIELD_SOURCE.REVISION, revision)
                .set(METADATA_FIELD_SOURCE.UPDATED_AT, ts)
                .onConflict(METADATA_FIELD_SOURCE.METADATA_ID, METADATA_FIELD_SOURCE.FIELD_NAME)
                .doUpdate()
                .set(METADATA_FIELD_SOURCE.PROVIDER_ID, providerId.value)
                .set(METADATA_FIELD_SOURCE.REVISION, revision)
                .set(METADATA_FIELD_SOURCE.UPDATED_AT, ts)
                .awaitFirstOrNull()
        }
    }

    private fun movieScalarFields(record: ProviderRecord.Movie): Map<String, String?> =
        mapOf(
            "title" to record.title,
            "original_title" to record.originalTitle,
            "overview" to record.overview,
            "trailer_id" to record.validTrailerId,
            "tagline" to record.tagline,
            "runtime" to record.runtime?.toString(),
            "release_date" to record.releaseDate?.toString(),
            "content_rating" to record.certification,
            "tmdb_id" to record.tmdbId?.toString(),
            "imdb_id" to record.imdbId,
            "tmdb_rating" to record.tmdbRating?.toString(),
        )

    companion object {
        private val INCOMPLETE_AGAIN_AFTER = 3.days

        private fun epochSeconds(instant: Instant): Long = instant.toEpochMilliseconds()
    }
}
