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
package anystream.db

import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PREPARED_VERSION
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PreparedVersionState
import anystream.models.VideoQuality
import anystream.models.api.PreparedVersionView
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.coroutines.reactive.awaitSingle
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.noCondition
import org.jooq.impl.DSL.select
import org.jooq.impl.DSL.sum

private const val CHUNK_SIZE = 500

/** A version in the queue. */
data class QueuedVersion(
    val id: Int,
    val mediaLinkId: MediaLinkId,
    val filePath: String,
    val quality: VideoQuality,
)

/** A version that was converted. */
data class ReadyVersion(
    val id: Int,
    /** Of the original when it was converted. */
    val fileVersion: String,
    val filePath: String,
    /** What the last scan of the library found, null before it reads the file. */
    val scannedVersion: String?,
)

/** The versions that are converted in advance, see [PreparedVersionState]. */
@SingleIn(ServerScope::class)
@Inject
class PreparedVersionDao(
    private val db: DSLContext,
) {
    /**
     * Those that failed or weren't needed are tried again.
     *
     * @return how many are new in the queue, which keeps the order of [mediaLinkIds].
     */
    suspend fun order(
        mediaLinkIds: List<MediaLinkId>,
        quality: VideoQuality,
    ): Int = mediaLinkIds.distinct().chunked(CHUNK_SIZE).sumOf { insert(it, quality) }

    private suspend fun insert(
        mediaLinkIds: List<MediaLinkId>,
        quality: VideoQuality,
    ): Int {
        val rows = db.insertInto(
            PREPARED_VERSION,
            PREPARED_VERSION.MEDIA_LINK_ID,
            PREPARED_VERSION.HEIGHT,
            PREPARED_VERSION.BITRATE,
            PREPARED_VERSION.STATE,
        )
        return mediaLinkIds
            .fold(rows) { insert, id -> insert.values(id, quality.height, quality.bitrate, PreparedVersionState.QUEUED) }
            .onConflict(PREPARED_VERSION.MEDIA_LINK_ID, PREPARED_VERSION.HEIGHT, PREPARED_VERSION.BITRATE)
            .doUpdate()
            .set(PREPARED_VERSION.STATE, PreparedVersionState.QUEUED)
            .set(PREPARED_VERSION.PROBLEM, null as String?)
            .where(PREPARED_VERSION.STATE.`in`(PreparedVersionState.FAILED, PreparedVersionState.UNNEEDED))
            .awaitFirstOrNull() ?: 0
    }

    /** The next one in the queue after [lastId] whose original isn't missing. */
    suspend fun findNext(lastId: Int): QueuedVersion? =
        db
            .select(
                PREPARED_VERSION.ID,
                PREPARED_VERSION.MEDIA_LINK_ID,
                MEDIA_LINK.FILE_PATH,
                PREPARED_VERSION.HEIGHT,
                PREPARED_VERSION.BITRATE,
            ).from(PREPARED_VERSION)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(PREPARED_VERSION.MEDIA_LINK_ID))
            .where(
                PREPARED_VERSION.STATE.eq(PreparedVersionState.QUEUED),
                PREPARED_VERSION.ID.gt(lastId),
                MEDIA_LINK.FILE_PATH.isNotNull,
                isPresent(),
            ).orderBy(PREPARED_VERSION.ID)
            .limit(1)
            .awaitFirstOrNull()
            ?.let { (id, mediaLinkId, filePath, height, bitrate) ->
                QueuedVersion(id!!, mediaLinkId!!, filePath!!, VideoQuality(height!!, bitrate!!))
            }

    /** Those in the queue after [lastId] whose original isn't missing. */
    suspend fun countQueued(lastId: Int): Int =
        db
            .selectCount()
            .from(PREPARED_VERSION)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(PREPARED_VERSION.MEDIA_LINK_ID))
            .where(
                PREPARED_VERSION.STATE.eq(PreparedVersionState.QUEUED),
                PREPARED_VERSION.ID.gt(lastId),
                MEDIA_LINK.FILE_PATH.isNotNull,
                isPresent(),
            ).awaitSingle()
            .value1()

    suspend fun isQueued(id: Int): Boolean =
        db.fetchCountAsync(
            PREPARED_VERSION,
            PREPARED_VERSION.ID.eq(id).and(PREPARED_VERSION.STATE.eq(PreparedVersionState.QUEUED)),
        ) > 0

    /** @return false when it was deleted meanwhile. */
    suspend fun markReady(
        id: Int,
        fileVersion: String,
        sizeBytes: Long,
    ): Boolean =
        db
            .update(PREPARED_VERSION)
            .set(PREPARED_VERSION.STATE, PreparedVersionState.READY)
            .set(PREPARED_VERSION.FILE_VERSION, fileVersion)
            .set(PREPARED_VERSION.SIZE_BYTES, sizeBytes)
            .where(PREPARED_VERSION.ID.eq(id))
            .awaitFirstOrNull() == 1

    suspend fun markFailed(
        id: Int,
        problem: String,
    ) {
        db
            .update(PREPARED_VERSION)
            .set(PREPARED_VERSION.STATE, PreparedVersionState.FAILED)
            .set(PREPARED_VERSION.PROBLEM, problem)
            .where(PREPARED_VERSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    suspend fun markUnneeded(id: Int) {
        db
            .update(PREPARED_VERSION)
            .set(PREPARED_VERSION.STATE, PreparedVersionState.UNNEEDED)
            .where(PREPARED_VERSION.ID.eq(id))
            .awaitFirstOrNull()
    }

    /** Converts it again. @return false when there is no such version. */
    suspend fun requeue(id: Int): Boolean =
        db
            .update(PREPARED_VERSION)
            .set(PREPARED_VERSION.STATE, PreparedVersionState.QUEUED)
            .setNull(PREPARED_VERSION.PROBLEM)
            .setNull(PREPARED_VERSION.FILE_VERSION)
            .setNull(PREPARED_VERSION.SIZE_BYTES)
            .where(PREPARED_VERSION.ID.eq(id))
            .awaitFirstOrNull() == 1

    /** @return false when there is no such version. */
    suspend fun delete(id: Int): Boolean =
        db
            .deleteFrom(PREPARED_VERSION)
            .where(PREPARED_VERSION.ID.eq(id))
            .awaitFirstOrNull() == 1

    suspend fun deleteAll(state: PreparedVersionState) {
        db.deleteFrom(PREPARED_VERSION).where(PREPARED_VERSION.STATE.eq(state)).awaitFirstOrNull()
    }

    suspend fun findAllReady(): List<ReadyVersion> =
        db
            .select(
                PREPARED_VERSION.ID,
                PREPARED_VERSION.FILE_VERSION,
                MEDIA_LINK.FILE_PATH,
                MEDIA_LINK.SIZE_BYTES,
                MEDIA_LINK.MODIFIED_AT,
            ).from(PREPARED_VERSION)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(PREPARED_VERSION.MEDIA_LINK_ID))
            .where(PREPARED_VERSION.STATE.eq(PreparedVersionState.READY))
            .fetchAsync()
            .await()
            .map { (id, fileVersion, filePath, sizeBytes, modifiedAt) ->
                ReadyVersion(
                    id = id!!,
                    fileVersion = fileVersion.orEmpty(),
                    filePath = filePath.orEmpty(),
                    scannedVersion = if (sizeBytes == null || modifiedAt == null) null else "$sizeBytes-$modifiedAt",
                )
            }

    /** The converted versions of a file, none when it was replaced since then. */
    suspend fun findReady(
        mediaLinkId: MediaLinkId,
        fileVersion: String,
    ): Map<Int, VideoQuality> =
        db
            .select(PREPARED_VERSION.ID, PREPARED_VERSION.HEIGHT, PREPARED_VERSION.BITRATE)
            .from(PREPARED_VERSION)
            .where(
                PREPARED_VERSION.MEDIA_LINK_ID.eq(mediaLinkId),
                PREPARED_VERSION.STATE.eq(PreparedVersionState.READY),
                PREPARED_VERSION.FILE_VERSION.eq(fileVersion),
            ).fetchAsync()
            .await()
            .associate { (id, height, bitrate) -> id!! to VideoQuality(height!!, bitrate!!) }

    /** Those of [mediaLinkIds] with a converted version, which can be outdated. */
    suspend fun findPrepared(mediaLinkIds: Collection<MediaLinkId>): Set<MediaLinkId> =
        db
            .select(PREPARED_VERSION.MEDIA_LINK_ID)
            .from(PREPARED_VERSION)
            .where(PREPARED_VERSION.MEDIA_LINK_ID.`in`(mediaLinkIds), PREPARED_VERSION.STATE.eq(PreparedVersionState.READY))
            .fetchAsync()
            .await()
            .map { it.value1()!! }
            .toSet()

    suspend fun fetchUsedBytes(): Long =
        db
            .select(sum(PREPARED_VERSION.SIZE_BYTES))
            .from(PREPARED_VERSION)
            .awaitSingle()
            .value1()
            ?.toLong() ?: 0

    suspend fun countByState(): Map<PreparedVersionState, Int> =
        db
            .select(PREPARED_VERSION.STATE, count())
            .from(PREPARED_VERSION)
            .groupBy(PREPARED_VERSION.STATE)
            .fetchAsync()
            .await()
            .associate { (state, count) -> state!! to count }

    /** Those in the queue come in its order, all others with the newest first. */
    suspend fun find(
        titleId: MetadataId?,
        state: PreparedVersionState?,
        offset: Int,
        limit: Int,
    ): List<PreparedVersionView> {
        val show = METADATA.`as`("show")
        return db
            .select(
                PREPARED_VERSION,
                MEDIA_LINK.FILE_PATH,
                METADATA.ID,
                METADATA.TITLE,
                METADATA.PARENT_INDEX,
                METADATA.INDEX,
                show.TITLE,
            ).from(PREPARED_VERSION)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(PREPARED_VERSION.MEDIA_LINK_ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .leftJoin(show)
            .on(show.ID.eq(METADATA.ROOT_ID))
            .where(isWanted(titleId, state))
            .orderBy(if (state == PreparedVersionState.QUEUED) PREPARED_VERSION.ID.asc() else PREPARED_VERSION.ID.desc())
            .limit(limit)
            .offset(offset)
            .fetchAsync()
            .await()
            .map { (version, filePath, metadataId, title, season, episode, showTitle) ->
                PreparedVersionView(
                    id = version.id!!,
                    title = title ?: filePath.orEmpty().substringAfterLast('/').substringAfterLast('\\'),
                    showTitle = showTitle,
                    season = season,
                    episode = episode,
                    metadataId = metadataId,
                    quality = VideoQuality(version.height, version.bitrate),
                    state = version.state,
                    sizeBytes = version.sizeBytes,
                    problem = version.problem,
                )
            }
    }

    suspend fun countAll(
        titleId: MetadataId?,
        state: PreparedVersionState?,
    ): Int = db.fetchCountAsync(PREPARED_VERSION, isWanted(titleId, state))

    /** @param titleId a movie or an episode, or the season or show that it belongs to. */
    private fun isWanted(
        titleId: MetadataId?,
        state: PreparedVersionState?,
    ): Condition {
        val isOfTitle = titleId?.let {
            val titles = select(METADATA.ID)
                .from(METADATA)
                .where(
                    METADATA.ID
                        .eq(titleId)
                        .or(METADATA.PARENT_ID.eq(titleId))
                        .or(METADATA.ROOT_ID.eq(titleId)),
                )
            val files = select(MEDIA_LINK.ID).from(MEDIA_LINK).where(MEDIA_LINK.METADATA_ID.`in`(titles))
            val filesWithOthers = select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
                .from(MEDIA_LINK_EPISODE)
                .where(MEDIA_LINK_EPISODE.METADATA_ID.`in`(titles))
            PREPARED_VERSION.MEDIA_LINK_ID.`in`(files).or(PREPARED_VERSION.MEDIA_LINK_ID.`in`(filesWithOthers))
        }
        val isInState = state?.let { PREPARED_VERSION.STATE.eq(state) }
        return (isOfTitle ?: noCondition()).and(isInState ?: noCondition())
    }
}
