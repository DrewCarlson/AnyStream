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

import anystream.db.tables.records.MediaLinkRecord
import anystream.db.tables.records.StreamEncodingRecord
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.STREAM_ENCODING
import anystream.db.util.*
import anystream.di.ServerScope
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.ProblemCode
import anystream.models.StreamEncoding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.length
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

/** Tuple result of [MediaLinkDao.countsByBasePath]. */
data class MediaLinkBaseCounts(
    val total: Int,
    val unmatched: Int,
    val broken: Int,
    val ready: Int = 0,
)

// @Poko
data class MediaLinkMetadataUpdate(
    val mediaLinkId: MediaLinkId,
    val metadataId: MetadataId? = null,
    val rootMetadataId: MetadataId? = null,
)

@SingleIn(ServerScope::class)
@Inject
class MediaLinkDao(
    private val db: DSLContext,
) {
    suspend fun all(): List<MediaLink> {
        return db.selectFrom(MEDIA_LINK).awaitInto()
    }

    suspend fun insertLink(link: MediaLink): Boolean {
        return db
            .insertInto(MEDIA_LINK)
            .set(MediaLinkRecord(link))
            .awaitFirst() == 1
    }

    suspend fun insertStreamDetails(streams: List<StreamEncoding>) {
        val records = streams.map { StreamEncodingRecord(it) }
        db.batchInsert(records).executeAsync().await()
    }

    suspend fun countStreamDetails(mediaLinkId: MediaLinkId): Int {
        return db.fetchCountAsync(STREAM_ENCODING, STREAM_ENCODING.MEDIA_LINK_ID.eq(mediaLinkId))
    }

    /**
     * Returns (matched, unmatched) counts for media links whose directory falls in [directoryIds].
     * "Matched" is a link with a metadata row (itself or via its parent). Only
     * video and audio files count as unmatched.
     */
    suspend fun countMatchedUnmatchedByDirectoryIds(directoryIds: Collection<DirectoryId>): Pair<Int, Int> {
        if (directoryIds.isEmpty()) return 0 to 0
        val matched = db.fetchCountAsync(
            MEDIA_LINK,
            MEDIA_LINK.DIRECTORY_ID
                .`in`(directoryIds)
                .and(
                    MEDIA_LINK.METADATA_ID.isNotNull
                        .or(MEDIA_LINK.ROOT_METADATA_ID.isNotNull),
                ),
        )
        val unmatched = db.fetchCountAsync(
            MEDIA_LINK,
            MEDIA_LINK.DIRECTORY_ID
                .`in`(directoryIds)
                .and(MEDIA_LINK.DESCRIPTOR.`in`(Descriptor.VIDEO, Descriptor.AUDIO))
                .and(MEDIA_LINK.METADATA_ID.isNull)
                .and(MEDIA_LINK.ROOT_METADATA_ID.isNull),
        )
        return matched to unmatched
    }

    suspend fun findStreamEncodings(mediaLinkId: MediaLinkId): List<StreamEncoding> {
        return db
            .selectFrom(STREAM_ENCODING)
            .where(STREAM_ENCODING.MEDIA_LINK_ID.eq(mediaLinkId))
            .awaitInto()
    }

    suspend fun findStreamEncodings(mediaLinkIds: List<MediaLinkId>): Map<MediaLinkId, List<StreamEncoding>> {
        return db
            .selectFrom(STREAM_ENCODING)
            .where(STREAM_ENCODING.MEDIA_LINK_ID.`in`(mediaLinkIds))
            .awaitInto<StreamEncoding>()
            .groupBy { it.mediaLinkId }
    }

    /** Links files to other titles. The positions in them stay valid and belong to the new title. */
    suspend fun updateMetadataIds(updateModels: List<MediaLinkMetadataUpdate>) {
        val updateTime = Clock.System.now()
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            updateModels.forEach { update ->
                tx
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.METADATA_ID, update.metadataId)
                    .set(MEDIA_LINK.ROOT_METADATA_ID, update.rootMetadataId)
                    .set(MEDIA_LINK.UPDATED_AT, updateTime)
                    .where(MEDIA_LINK.ID.eq(update.mediaLinkId))
                    .awaitFirstOrNull()
                if (update.metadataId != null) {
                    tx
                        .update(PLAYBACK_STATE)
                        .set(PLAYBACK_STATE.METADATA_ID, update.metadataId)
                        .where(PLAYBACK_STATE.MEDIA_LINK_ID.eq(update.mediaLinkId))
                        .awaitFirstOrNull()
                }
            }
        }
    }

    suspend fun updateMetadataIds(update: MediaLinkMetadataUpdate) = updateMetadataIds(listOf(update))

    suspend fun descriptorForId(mediaLinkId: MediaLinkId): Descriptor? {
        return db
            .select(MEDIA_LINK.DESCRIPTOR)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .awaitFirstOrNullInto()
    }

    suspend fun findById(mediaLinkId: MediaLinkId): MediaLink? {
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .awaitFirstOrNullInto()
    }

    suspend fun findByIds(mediaLinkIds: List<MediaLinkId>): List<MediaLink> {
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.`in`(mediaLinkIds))
            .awaitInto()
    }

    suspend fun findByMetadataId(metadataId: MetadataId): List<MediaLink> {
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.METADATA_ID.eq(metadataId))
            .awaitInto()
    }

    suspend fun findByMetadataIds(ids: List<MetadataId>): List<MediaLink> {
        if (ids.isEmpty()) return emptyList()
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.METADATA_ID.`in`(ids))
            .awaitInto()
    }

    suspend fun findByRootMetadataIds(ids: List<MetadataId>): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(ids))
            .awaitInto()
    }

    /** The library with files of the movie or show [titleId]. */
    suspend fun findLibraryId(titleId: MetadataId): LibraryId? {
        return db
            .select(DIRECTORY.LIBRARY_ID)
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(
                MEDIA_LINK.METADATA_ID.eq(titleId).or(MEDIA_LINK.ROOT_METADATA_ID.eq(titleId)),
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
            ).orderBy(DIRECTORY.LIBRARY_ID)
            .limit(1)
            .awaitFirstOrNullInto()
    }

    /** Unlinked files next to those of the show [showId], whose episode its metadata didn't contain. */
    suspend fun findFilesMissingEpisode(showId: MetadataId): List<MediaLink> {
        val showFiles = MEDIA_LINK.`as`("show_files")
        val seasonFolder = DIRECTORY.`as`("season_folder")
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(MEDIA_LINK.METADATA_ID.isNull)
            .and(
                MEDIA_LINK.ID.`in`(
                    DSL
                        .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID)
                        .from(MEDIA_LINK_PROBLEM)
                        .where(MEDIA_LINK_PROBLEM.CODE.eq(ProblemCode.NEEDS_EPISODE.name)),
                ),
            ).and(
                DIRECTORY.PARENT_ID.`in`(
                    DSL
                        .select(seasonFolder.PARENT_ID)
                        .from(showFiles)
                        .join(seasonFolder)
                        .on(seasonFolder.ID.eq(showFiles.DIRECTORY_ID))
                        .where(showFiles.ROOT_METADATA_ID.eq(showId)),
                ),
            ).awaitInto()
    }

    suspend fun findByBasePathAndDescriptor(
        basePath: String,
        descriptor: Descriptor,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath))
            .and(MEDIA_LINK.DESCRIPTOR.eq(descriptor))
            .awaitInto()
    }

    suspend fun findByBasePathAndDescriptors(
        basePath: String,
        descriptor: List<Descriptor>,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath))
            .and(MEDIA_LINK.DESCRIPTOR.`in`(descriptor))
            .awaitInto()
    }

    /** The files at or below [basePath] with an open problem of the kind [code]. */
    suspend fun findIdsWithProblem(
        basePath: String,
        code: ProblemCode,
    ): Set<MediaLinkId> =
        db
            .select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath))
            .and(hasProblem(listOf(code)))
            .awaitInto<MediaLinkId>()
            .toSet()

    suspend fun findByDirectoryId(directoryId: DirectoryId): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.DIRECTORY_ID.eq(directoryId))
            .awaitInto()
    }

    suspend fun findByDirectoryIdAndDescriptor(
        directoryId: DirectoryId,
        descriptor: Descriptor,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.DIRECTORY_ID.eq(directoryId))
            .and(MEDIA_LINK.DESCRIPTOR.eq(descriptor))
            .awaitInto()
    }

    suspend fun findByFilePath(filePath: String): MediaLink? {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.eq(filePath))
            .awaitFirstOrNullInto()
    }

    suspend fun findIdsByMediaLinkIdAndDescriptors(
        mediaLinkId: MediaLinkId,
        descriptors: List<Descriptor>,
    ): List<MediaLinkId> {
        return db
            .select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .where(
                DSL.or(
                    MEDIA_LINK.ID.eq(mediaLinkId),
                    // TODO: MEDIA_LINK.PARENT_GID.eq(mediaLinkGid)
                ),
            ).and(MEDIA_LINK.DESCRIPTOR.`in`(descriptors))
            .awaitInto()
    }

    suspend fun findByBasePath(
        basePath: String,
        excludedPaths: List<String> = emptyList(),
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath, excludedPaths))
            .awaitInto()
    }

    /**
     * Triple of (total, unmatched, broken) media-link counts under [basePath]
     * (matched by file-path prefix). Powers the folder activity card's
     * static stats — items, unmatched, broken — without the caller loading
     * every link into memory.
     *
     * - `total`: any media-link at or below [basePath].
     * - `unmatched`: see [isUnmatched].
     * - `broken`: see [isBroken].
     */
    suspend fun countsByBasePath(basePath: String): MediaLinkBaseCounts {
        val pathPredicate = MEDIA_LINK.FILE_PATH.isWithinPath(basePath)
        val total = db.fetchCountAsync(MEDIA_LINK, pathPredicate)
        val unmatched = db.fetchCountAsync(MEDIA_LINK, pathPredicate.and(isUnmatched()))
        val broken = db.fetchCountAsync(MEDIA_LINK, pathPredicate.and(isBroken()))
        return MediaLinkBaseCounts(
            total = total,
            unmatched = unmatched,
            broken = broken,
            ready = db.fetchCountAsync(MEDIA_LINK, pathPredicate.and(MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name))),
        )
    }

    suspend fun findAllFilePaths(): List<String> {
        return db
            .select(MEDIA_LINK.FILE_PATH)
            .from(MEDIA_LINK)
            .where(length(MEDIA_LINK.FILE_PATH).greaterThan(0))
            .awaitInto()
    }

    suspend fun deleteByMetadataId(metadataId: MetadataId) {
        db
            .deleteFrom(MEDIA_LINK)
            .where(MEDIA_LINK.METADATA_ID.eq(metadataId))
            .awaitFirstOrNull()
    }

    suspend fun deleteByRootMetadataId(rootMetadataId: MetadataId) {
        db
            .deleteFrom(MEDIA_LINK)
            .where(MEDIA_LINK.ROOT_METADATA_ID.eq(rootMetadataId))
            .awaitFirstOrNull()
    }

    suspend fun deleteByBasePath(
        filePath: String,
        excludedPaths: List<String> = emptyList(),
    ): List<MediaLinkId> {
        val filterCondition = MEDIA_LINK.FILE_PATH.isWithinPath(filePath, excludedPaths)
        val ids: List<MediaLinkId> = db
            .select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .where(filterCondition)
            .awaitInto()
        // TODO: verify list of removed ids and filter the results
        val deleted = db
            .deleteFrom(MEDIA_LINK)
            .where(filterCondition)
            .awaitFirstOrNull() == ids.size

        return if (deleted) ids else emptyList()
    }

    suspend fun deleteDownloadByHash(hash: String): Boolean {
        return db
            .deleteFrom(MEDIA_LINK)
            .where(MEDIA_LINK.HASH.eq(hash))
            .awaitFirstOrNull() == 1
    }

    suspend fun deleteById(id: MediaLinkId): Boolean {
        return db
            .deleteFrom(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(id))
            .awaitFirstOrNull() == 1
    }

    /**
     * Set the lifecycle state for [mediaLinkId]. Optionally clears or sets the
     * `lifecycle_error` column. Stamps `lifecycle_updated_at` with the current
     * epoch millis.
     */
    suspend fun setLifecycleState(
        mediaLinkId: MediaLinkId,
        state: LifecycleState,
    ): Boolean {
        val now = System.currentTimeMillis()
        val rows = db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.LIFECYCLE_STATE, state.name)
            .set(MEDIA_LINK.LIFECYCLE_UPDATED_AT, now)
            .set(MEDIA_LINK.UPDATED_AT, Clock.System.now())
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .awaitFirstOrNull()
        return rows == 1
    }

    /**
     * Read the current [LifecycleState] for [mediaLinkId], if known.
     */
    suspend fun getLifecycleState(mediaLinkId: MediaLinkId): LifecycleState? {
        val raw: String? = db
            .select(MEDIA_LINK.LIFECYCLE_STATE)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .awaitFirstOrNullInto()
        return raw?.let { runCatching { LifecycleState.valueOf(it) }.getOrNull() }
    }

    /** Local videos whose streams are known, newest first. */
    suspend fun findAnalyzedVideos(): List<MediaLink> {
        // The state changes to ready only after others are told that a file is enriched.
        val states = listOf(LifecycleState.ENRICHED.name, LifecycleState.READY.name)
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL))
            .and(MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO))
            .and(MEDIA_LINK.LIFECYCLE_STATE.`in`(states))
            .orderBy(MEDIA_LINK.CREATED_AT.desc())
            .awaitInto()
    }

    suspend fun findLinksToAnalyze(limit: Int = -1): List<MediaLinkId> {
        // todo: add flag to media link when it cannot be probed, then filter here
        return db
            .select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .leftJoin(STREAM_ENCODING)
            .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
            .where(STREAM_ENCODING.MEDIA_LINK_ID.isNull)
            .run {
                if (limit == -1) {
                    this
                } else {
                    limit(limit)
                }
            }.awaitInto()
    }
}

/** True for media links with an open problem of one of [codes]. */
fun hasProblem(codes: Collection<ProblemCode>): Condition =
    DSL.exists(
        DSL
            .selectOne()
            .from(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.eq(MEDIA_LINK.ID))
            .and(MEDIA_LINK_PROBLEM.CODE.`in`(codes.map { it.name })),
    )

/** No title matched: an open NO_MATCH problem, or a scanned file that was never matched. */
fun isUnmatched(): Condition =
    hasProblem(listOf(ProblemCode.NO_MATCH)).or(
        MEDIA_LINK.LIFECYCLE_STATE
            .eq(LifecycleState.SCANNED.name)
            .and(MEDIA_LINK.METADATA_ID.isNull)
            .and(MEDIA_LINK.ROOT_METADATA_ID.isNull),
    )

/** Stopped by anything other than a missing match. */
fun isBroken(): Condition =
    hasProblem(ProblemCode.entries.filter { it.needsAttention && it != ProblemCode.NO_MATCH })
        .or(MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.FAILED.name))
        .and(isUnmatched().not())
