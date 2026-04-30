package anystream.metadata.core

import anystream.commands.WorkerOutcome
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.di.ServerScope
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageSource
import anystream.metadata.core.api.ProviderRecord
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.DSLContext
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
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
        override val pendingImages: List<PendingImageDownload>,
    ) : MetadataMutation
}

/**
 * A queued image fetch the metadata-manager core could not perform inline.
 */
data class PendingImageDownload(
    val metadataId: MetadataId,
    val rootMetadataId: MetadataId,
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
    private val refreshCadence: RefreshCadence? = null,
) {

    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun write(
        record: ProviderRecord,
        providerId: ProviderId,
    ): WorkerOutcome<MetadataMutation> = try {
        WorkerOutcome.Success(
            when (record) {
                is ProviderRecord.Movie -> writeMovie(record, providerId)
                is ProviderRecord.TvShow -> writeTvShow(record, providerId)
                is ProviderRecord.TvSeason -> error("Season-only writes are not supported in Step 6")
                is ProviderRecord.TvEpisode -> error("Episode-only writes are not supported in Step 6")
            },
        )
    } catch (e: Throwable) {
        logger.warn("MetadataWriter failure on ${record.remoteId}", e)
        WorkerOutcome.Failure.DatabaseFailure(cause = e)
    }

    private suspend fun nextRefreshFor(record: ProviderRecord, now: Instant): Long? {
        val cadence = refreshCadence ?: return null
        return runCatching { cadence.computeNextRefreshAt(record, now) }
            .getOrNull()
            ?.toEpochMilliseconds()
    }

    // ---- Movie --------------------------------------------------------------

    private suspend fun writeMovie(
        record: ProviderRecord.Movie,
        providerId: ProviderId,
    ): MetadataMutation.Movie {
        val metadataId = MetadataId(record.remoteId.canonical)
        val now = Clock.System.now()
        val existingRevision = currentRevision(metadataId)
        val nextRevision = (existingRevision ?: 0) + 1
        val inserted = existingRevision == null
        val nextRefreshAt = nextRefreshFor(record, now)

        upsertMetadataRow(
            id = metadataId,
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
            mediaType = MediaType.MOVIE,
            mediaKind = MediaKind.MOVIE,
            providerId = providerId,
            revision = nextRevision,
            now = now,
            insert = inserted,
            nextRefreshAt = nextRefreshAt,
        )

        writeFieldSources(
            metadataId = metadataId,
            providerId = providerId,
            revision = nextRevision,
            updatedAt = now,
            fields = movieScalarFields(record),
        )

        val pending = record.images.map { source ->
            PendingImageDownload(
                metadataId = metadataId,
                rootMetadataId = metadataId,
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
        val showId = MetadataId(record.remoteId.canonical)
        val now = Clock.System.now()
        val existingRevision = currentRevision(showId)
        val nextRevision = (existingRevision ?: 0) + 1
        val inserted = existingRevision == null
        val nextRefreshAt = nextRefreshFor(record, now)

        upsertMetadataRow(
            id = showId,
            parentId = null,
            rootId = null,
            title = record.title,
            overview = record.overview ?: "",
            tmdbId = record.tmdbId,
            firstAvailableAt = record.firstAirDate,
            mediaType = MediaType.TV_SHOW,
            mediaKind = MediaKind.TV,
            tmdbRating = record.tmdbRating,
            contentRating = record.certification,
            providerId = providerId,
            revision = nextRevision,
            now = now,
            insert = inserted,
            nextRefreshAt = nextRefreshAt,
        )
        writeFieldSources(
            metadataId = showId,
            providerId = providerId,
            revision = nextRevision,
            updatedAt = now,
            fields = mapOf(
                "title" to record.title,
                "overview" to record.overview,
                "first_air_date" to record.firstAirDate?.toString(),
                "tmdb_rating" to record.tmdbRating?.toString(),
                "certification" to record.certification,
            ),
        )

        val seasonIds = mutableListOf<MetadataId>()
        val episodeIds = mutableListOf<MetadataId>()
        val pending = mutableListOf<PendingImageDownload>()
        record.images.forEach { src -> pending += PendingImageDownload(showId, showId, src) }

        for (season in record.seasons) {
            val seasonId = MetadataId(season.remoteId.canonical)
            seasonIds += seasonId
            val seasonExisting = currentRevision(seasonId)
            val seasonRevision = (seasonExisting ?: 0) + 1
            upsertMetadataRow(
                id = seasonId,
                parentId = showId,
                rootId = showId,
                title = season.title ?: "Season ${season.seasonNumber}",
                overview = season.overview ?: "",
                tmdbId = season.tmdbId,
                firstAvailableAt = season.airDate,
                index = season.seasonNumber,
                mediaType = MediaType.TV_SEASON,
                mediaKind = MediaKind.TV,
                providerId = providerId,
                revision = seasonRevision,
                now = now,
                insert = seasonExisting == null,
                nextRefreshAt = nextRefreshFor(season, now),
            )
            season.images.forEach { src ->
                pending += PendingImageDownload(seasonId, showId, src)
            }
            for (episode in season.episodes) {
                val episodeId = MetadataId(episode.remoteId.canonical)
                episodeIds += episodeId
                val episodeExisting = currentRevision(episodeId)
                val episodeRevision = (episodeExisting ?: 0) + 1
                upsertMetadataRow(
                    id = episodeId,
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
                    insert = episodeExisting == null,
                    nextRefreshAt = nextRefreshFor(episode, now),
                )
                episode.images.forEach { src ->
                    pending += PendingImageDownload(episodeId, showId, src)
                }
            }
        }

        return MetadataMutation.TvShow(
            metadataId = showId,
            revision = nextRevision,
            inserted = inserted,
            seasonIds = seasonIds,
            episodeIds = episodeIds,
            pendingImages = pending,
        )
    }

    // ---- helpers ------------------------------------------------------------

    @Suppress("LongParameterList")
    private suspend fun upsertMetadataRow(
        id: MetadataId,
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
        mediaType: MediaType,
        mediaKind: MediaKind,
        providerId: ProviderId,
        revision: Int,
        now: Instant,
        insert: Boolean,
        nextRefreshAt: Long? = null,
    ) {
        if (insert) {
            db.insertInto(METADATA)
                .set(METADATA.ID, id)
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
                .set(METADATA.CREATED_AT, now)
                .set(METADATA.UPDATED_AT, now)
                .set(METADATA.MEDIA_KIND, mediaKind)
                .set(METADATA.MEDIA_TYPE, mediaType)
                .set(METADATA.METADATA_REVISION, revision)
                .set(METADATA.PROVIDER_ID, providerId.value)
                .set(METADATA.LAST_REFRESHED_AT, epochSeconds(now))
                .set(METADATA.NEXT_REFRESH_AT, nextRefreshAt)
                .executeAsync()
                .await()
        } else {
            db.update(METADATA)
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
                .set(METADATA.UPDATED_AT, now)
                .set(METADATA.METADATA_REVISION, revision)
                .set(METADATA.PROVIDER_ID, providerId.value)
                .set(METADATA.LAST_REFRESHED_AT, epochSeconds(now))
                .set(METADATA.NEXT_REFRESH_AT, nextRefreshAt)
                .where(METADATA.ID.eq(id))
                .executeAsync()
                .await()
        }
    }

    private suspend fun currentRevision(metadataId: MetadataId): Int? {
        val row = db
            .select(METADATA.METADATA_REVISION)
            .from(METADATA)
            .where(METADATA.ID.eq(metadataId))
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
            db.insertInto(METADATA_FIELD_SOURCE)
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
                .executeAsync()
                .await()
        }
    }

    private fun movieScalarFields(record: ProviderRecord.Movie): Map<String, String?> = mapOf(
        "title" to record.title,
        "overview" to record.overview,
        "tagline" to record.tagline,
        "runtime" to record.runtime?.toString(),
        "release_date" to record.releaseDate?.toString(),
        "certification" to record.certification,
        "tmdb_id" to record.tmdbId?.toString(),
        "imdb_id" to record.imdbId,
        "tmdb_rating" to record.tmdbRating?.toString(),
    )

    companion object {
        private fun epochSeconds(instant: Instant): Long =
            instant.toEpochMilliseconds()
    }
}
