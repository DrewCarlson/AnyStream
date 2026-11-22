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
import anystream.models.PlaybackState
import anystream.models.ProblemCode
import anystream.models.StreamEncoding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirst
import kotlinx.coroutines.reactive.awaitFirstOrNull
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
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

/** What a scan read about the file of [mediaLinkId]. */
class MediaLinkVersion(
    val mediaLinkId: MediaLinkId,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/** The records of files. Those of missing files are only returned by functions that say so. */
@SingleIn(ServerScope::class)
@Inject
class MediaLinkDao(
    private val db: DSLContext,
) {
    suspend fun all(): List<MediaLink> {
        return db.selectFrom(MEDIA_LINK).where(isPresent()).awaitInto()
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
                .and(isPresent())
                .and(
                    MEDIA_LINK.METADATA_ID.isNotNull
                        .or(MEDIA_LINK.ROOT_METADATA_ID.isNotNull),
                ),
        )
        val unmatched = db.fetchCountAsync(
            MEDIA_LINK,
            MEDIA_LINK.DIRECTORY_ID
                .`in`(directoryIds)
                .and(isPresent())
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

    /** Also finds missing files. */
    suspend fun findById(mediaLinkId: MediaLinkId): MediaLink? {
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId))
            .awaitFirstOrNullInto()
    }

    /** Also finds missing files. */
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
            .where(MEDIA_LINK.METADATA_ID.eq(metadataId), isPresent())
            .awaitInto()
    }

    suspend fun findByMetadataIds(ids: List<MetadataId>): List<MediaLink> {
        if (ids.isEmpty()) return emptyList()
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.METADATA_ID.`in`(ids), isPresent())
            .awaitInto()
    }

    suspend fun findByRootMetadataIds(ids: List<MetadataId>): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(ids), isPresent())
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
                isPresent(),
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
            .where(MEDIA_LINK.METADATA_ID.isNull, isPresent())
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
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath), isPresent())
            .and(MEDIA_LINK.DESCRIPTOR.eq(descriptor))
            .awaitInto()
    }

    suspend fun findByBasePathAndDescriptors(
        basePath: String,
        descriptor: List<Descriptor>,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath), isPresent())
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
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath), isPresent())
            .and(hasProblem(listOf(code)))
            .awaitInto<MediaLinkId>()
            .toSet()

    suspend fun findByDirectoryId(directoryId: DirectoryId): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.DIRECTORY_ID.eq(directoryId), isPresent())
            .awaitInto()
    }

    suspend fun findByDirectoryIdAndDescriptor(
        directoryId: DirectoryId,
        descriptor: Descriptor,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.DIRECTORY_ID.eq(directoryId), isPresent())
            .and(MEDIA_LINK.DESCRIPTOR.eq(descriptor))
            .awaitInto()
    }

    /** Also finds a missing file. */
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
        includeMissing: Boolean = false,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.FILE_PATH.isWithinPath(basePath, excludedPaths),
                if (includeMissing) DSL.noCondition() else isPresent(),
            ).awaitInto()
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
        val pathPredicate = MEDIA_LINK.FILE_PATH.isWithinPath(basePath).and(isPresent())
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
            .where(length(MEDIA_LINK.FILE_PATH).greaterThan(0), isPresent())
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
            .and(isPresent())
            .orderBy(MEDIA_LINK.CREATED_AT.desc())
            .awaitInto()
    }

    /** The files directly in a directory, with missing ones. */
    suspend fun findAllInDirectory(directoryId: DirectoryId): List<MediaLink> =
        db.selectFrom(MEDIA_LINK).where(MEDIA_LINK.DIRECTORY_ID.eq(directoryId)).awaitInto()

    /** The missing files of a library or of all libraries, those that disappeared last come first. */
    suspend fun findMissing(libraryId: LibraryId? = null): List<MediaLink> {
        val directories = DSL.select(DIRECTORY.ID).from(DIRECTORY).where(DIRECTORY.LIBRARY_ID.eq(libraryId))
        return db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.MISSING_SINCE.isNotNull,
                if (libraryId == null) DSL.noCondition() else MEDIA_LINK.DIRECTORY_ID.`in`(directories),
            ).orderBy(MEDIA_LINK.MISSING_SINCE.desc(), MEDIA_LINK.FILE_PATH)
            .awaitInto()
    }

    /** The missing files of a movie or episode. */
    suspend fun findMissingByMetadataId(metadataId: MetadataId): List<MediaLink> =
        db.selectFrom(MEDIA_LINK).where(MEDIA_LINK.METADATA_ID.eq(metadataId), MEDIA_LINK.MISSING_SINCE.isNotNull).awaitInto()

    /** Other records of the same kind of file with the size and about the time of [link], with missing files. */
    suspend fun findSameVersion(link: MediaLink): List<MediaLink> {
        val modifiedAt = link.modifiedAt
        if ((link.sizeBytes ?: 0) == 0L || modifiedAt == null) return emptyList()
        return db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.SIZE_BYTES.eq(link.sizeBytes),
                MEDIA_LINK.MODIFIED_AT.between(modifiedAt - TIME_PRECISION, modifiedAt + TIME_PRECISION),
                MEDIA_LINK.ID.ne(link.id),
                MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL),
                MEDIA_LINK.MEDIA_KIND.eq(link.mediaKind),
                MEDIA_LINK.DESCRIPTOR.eq(link.descriptor),
            ).awaitInto()
    }

    /** Hides the files at [paths] that weren't missing before, and returns their ids. */
    suspend fun markMissing(
        paths: List<String>,
        now: Long,
    ): List<MediaLinkId> =
        paths.chunked(MAX_VALUES).flatMap { chunk ->
            db
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.MISSING_SINCE, now)
                .where(MEDIA_LINK.FILE_PATH.`in`(chunk), isPresent())
                .returningResult(MEDIA_LINK.ID)
                .awaitInto()
        }

    /** The files of [ids] exist again. Those that couldn't be processed get another chance. */
    suspend fun clearMissing(ids: List<MediaLinkId>) {
        ids.chunked(MAX_VALUES).forEach { chunk ->
            db
                .update(MEDIA_LINK)
                .setNull(MEDIA_LINK.MISSING_SINCE)
                .set(MEDIA_LINK.LIFECYCLE_STATE, retriedState())
                .where(MEDIA_LINK.ID.`in`(chunk))
                .awaitFirstOrNull()
        }
    }

    /** If there are files in [folder] that weren't scanned since their version is stored. */
    suspend fun hasUnknownVersion(folder: String): Boolean =
        db
            .selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL),
                MEDIA_LINK.MODIFIED_AT.isNull,
                isPresent(),
                MEDIA_LINK.FILE_PATH.startsWith(folder),
            ).limit(1)
            .awaitFirstOrNull() != null

    suspend fun updateVersions(versions: List<MediaLinkVersion>) {
        if (versions.isEmpty()) return
        val updates = versions.map {
            db
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.SIZE_BYTES, it.sizeBytes)
                .set(MEDIA_LINK.MODIFIED_AT, it.modifiedAt)
                .where(MEDIA_LINK.ID.eq(it.mediaLinkId))
        }
        db.batch(updates).executeAsync().await()
    }

    /** Another file took the place of the old one. The title and positions stay, everything read from it is forgotten. */
    suspend fun replaceFile(version: MediaLinkVersion) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.deleteFrom(STREAM_ENCODING).where(STREAM_ENCODING.MEDIA_LINK_ID.eq(version.mediaLinkId)).awaitFirstOrNull()
            tx
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.SIZE_BYTES, version.sizeBytes)
                .set(MEDIA_LINK.MODIFIED_AT, version.modifiedAt)
                .set(
                    MEDIA_LINK.LIFECYCLE_STATE,
                    DSL
                        .`when`(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS), LifecycleState.NEW.name)
                        .otherwise(MEDIA_LINK.LIFECYCLE_STATE),
                ).set(MEDIA_LINK.UPDATED_AT, Clock.System.now())
                .where(MEDIA_LINK.ID.eq(version.mediaLinkId))
                .awaitFirstOrNull()
        }
    }

    /**
     * The file of [link] is now the one that a scan found as [new].
     *
     * @param keepsTitle false when its title has to be found again.
     * @return false when the record was changed or removed meanwhile.
     */
    suspend fun moveFile(
        link: MediaLink,
        new: MediaLink,
        keepsTitle: Boolean,
    ): Boolean {
        val update = db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.FILE_PATH, new.filePath)
            .set(MEDIA_LINK.DIRECTORY_ID, new.directoryId)
            .set(MEDIA_LINK.MODIFIED_AT, new.modifiedAt)
            .set(MEDIA_LINK.UPDATED_AT, Clock.System.now())
            .setNull(MEDIA_LINK.MISSING_SINCE)
        val withTitle = if (keepsTitle) {
            update.set(MEDIA_LINK.LIFECYCLE_STATE, retriedState())
        } else {
            update
                .setNull(MEDIA_LINK.METADATA_ID)
                .setNull(MEDIA_LINK.ROOT_METADATA_ID)
                .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.NEW.name)
        }
        return withTitle
            .where(MEDIA_LINK.ID.eq(link.id), MEDIA_LINK.FILE_PATH.eq(link.filePath))
            .awaitFirstOrNull() == 1
    }

    /**
     * Give the title and the positions of [old] to its copy [new], then remove [old].
     * Users with positions in both keep the later one.
     *
     * @param keepsTitle false when only the positions belong to [new].
     */
    suspend fun mergeInto(
        old: MediaLinkId,
        new: MediaLinkId,
        keepsTitle: Boolean,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val links = tx
                .selectFrom(MEDIA_LINK)
                .where(MEDIA_LINK.ID.`in`(old, new))
                .awaitInto<MediaLink>()
                .associateBy(MediaLink::id)
            val from = links[old] ?: return@transactionCoroutine false
            val to = links[new] ?: return@transactionCoroutine false
            // The title of the older file is the one that users know, and may have chosen.
            val isKnown = from.metadataId != null && (to.metadataId == null || to.createdAt > from.createdAt)
            val title = if (keepsTitle && isKnown) from else to
            if (title.metadataId != to.metadataId) {
                tx
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.METADATA_ID, title.metadataId)
                    .set(MEDIA_LINK.ROOT_METADATA_ID, title.rootMetadataId)
                    .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.NEW.name)
                    .where(MEDIA_LINK.ID.eq(new))
                    .awaitFirstOrNull()
            }
            tx.movePositions(old, new, title.metadataId)
            tx.deleteFrom(MEDIA_LINK).where(MEDIA_LINK.ID.eq(old)).awaitFirstOrNull() == 1
        }

    /**
     * Give the positions of [old] to [new], users with positions in both keep the later one.
     *
     * @return false when the files don't have the same movie or episode.
     */
    suspend fun movePositions(
        old: MediaLinkId,
        new: MediaLinkId,
    ): Boolean {
        val titleId = findById(old)?.metadataId ?: return false
        if (findById(new)?.metadataId != titleId) return false
        db.transactionCoroutine { it.dsl().movePositions(old, new, titleId) }
        return true
    }

    private suspend fun DSLContext.movePositions(
        old: MediaLinkId,
        new: MediaLinkId,
        metadataId: MetadataId?,
    ) {
        val outdated = selectFrom(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.MEDIA_LINK_ID.`in`(old, new))
            .awaitInto<PlaybackState>()
            .groupBy(PlaybackState::userId)
            .flatMap { (_, states) -> states.sortedByDescending(PlaybackState::updatedAt).drop(1) }
        deleteFrom(PLAYBACK_STATE).where(PLAYBACK_STATE.ID.`in`(outdated.map(PlaybackState::id))).awaitFirstOrNull()
        update(PLAYBACK_STATE)
            .set(PLAYBACK_STATE.MEDIA_LINK_ID, new)
            .run { metadataId?.let { set(PLAYBACK_STATE.METADATA_ID, it) } ?: this }
            .where(PLAYBACK_STATE.MEDIA_LINK_ID.`in`(old, new))
            .awaitFirstOrNull()
    }

    /** Returns the ids of the removed files, those that exist again are kept. */
    suspend fun deleteMissing(ids: List<MediaLinkId>): List<MediaLinkId> =
        ids.chunked(MAX_VALUES).flatMap { chunk ->
            db
                .deleteFrom(MEDIA_LINK)
                .where(MEDIA_LINK.ID.`in`(chunk), MEDIA_LINK.MISSING_SINCE.isNotNull)
                .returningResult(MEDIA_LINK.ID)
                .awaitInto()
        }

    suspend fun findLinksToAnalyze(limit: Int = -1): List<MediaLinkId> {
        // todo: add flag to media link when it cannot be probed, then filter here
        return db
            .select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .leftJoin(STREAM_ENCODING)
            .on(MEDIA_LINK.ID.eq(STREAM_ENCODING.MEDIA_LINK_ID))
            .where(STREAM_ENCODING.MEDIA_LINK_ID.isNull, isPresent())
            .run {
                if (limit == -1) {
                    this
                } else {
                    limit(limit)
                }
            }.awaitInto()
    }
}

/** SQLite limits the number of values in a statement. */
private const val MAX_VALUES = 500

/** Disks with FAT only store every other second. */
private const val TIME_PRECISION = 2_000L

/** The file wasn't missing in the last scan. */
fun isPresent(): Condition = MEDIA_LINK.MISSING_SINCE.isNull

/** The state in which a file is processed again when that failed before. */
private fun retriedState(): Field<String?> =
    DSL
        .`when`(
            MEDIA_LINK.LIFECYCLE_STATE
                .eq(LifecycleState.FAILED.name)
                .and(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS)),
            LifecycleState.NEW.name,
        ).otherwise(MEDIA_LINK.LIFECYCLE_STATE)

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
