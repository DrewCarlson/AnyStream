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
import anystream.db.tables.records.MediaLinkReleaseRecord
import anystream.db.tables.records.StreamEncodingRecord
import anystream.db.tables.references.ACQUISITION
import anystream.db.tables.references.ACQUISITION_FILE
import anystream.db.tables.references.ACQUISITION_ITEM
import anystream.db.tables.references.AUDIOBOOK_FILE
import anystream.db.tables.references.AUDIOBOOK_STATE
import anystream.db.tables.references.DETECTED_MARKER
import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.DOWNLOADED_SUBTITLE
import anystream.db.tables.references.JOB
import anystream.db.tables.references.KEPT_WATCHED
import anystream.db.tables.references.MARKER_SCAN
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.MEDIA_LINK_EPISODE
import anystream.db.tables.references.MEDIA_LINK_PROBLEM
import anystream.db.tables.references.MEDIA_LINK_RELEASE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.tables.references.PLAYBACK_STATE
import anystream.db.tables.references.PREPARED_VERSION
import anystream.db.tables.references.READING_STATE
import anystream.db.tables.references.RECYCLED_FILE
import anystream.db.tables.references.STREAM_ENCODING
import anystream.db.tables.references.WATCHED_MEDIA
import anystream.db.util.*
import anystream.db.util.awaitFirst
import anystream.db.util.awaitFirstOrNull
import anystream.db.util.awaitFirstOrNullInto
import anystream.di.ServerScope
import anystream.models.AcquisitionId
import anystream.models.AcquisitionItemState
import anystream.models.AcquisitionState
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.DirectoryId
import anystream.models.ImportStep
import anystream.models.KeptWatched
import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MediaLinkReleaseRow
import anystream.models.MediaLinkType
import anystream.models.MetadataId
import anystream.models.PlaybackState
import anystream.models.PreparedVersionState
import anystream.models.ProblemCode
import anystream.models.ReleaseOrigin
import anystream.models.Stage
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.UserId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.Record1
import org.jooq.Select
import org.jooq.impl.DSL
import org.jooq.impl.DSL.length
import kotlin.time.Clock
import kotlin.time.Instant

/** Tuple result of [MediaLinkDao.countsByBasePath]. */
data class MediaLinkBaseCounts(
    val total: Int,
    val unmatched: Int,
    val broken: Int,
    val ready: Int = 0,
)

// @Poko

/**
 * @property additionalEpisodeIds The episodes in the file after [metadataId].
 * @property filePath Where the file has to be, null when its name doesn't matter.
 * @property isChosen whether the user chose the title, see [MediaLink.chosenAt].
 * @property isNumberFromName whether the user only chose the show then, see [isEpisodeChosen].
 */
data class MediaLinkMetadataUpdate(
    val mediaLinkId: MediaLinkId,
    val metadataId: MetadataId? = null,
    val rootMetadataId: MetadataId? = null,
    val additionalEpisodeIds: List<MetadataId> = emptyList(),
    val filePath: String? = null,
    val isChosen: Boolean = false,
    val isNumberFromName: Boolean = false,
)

/** Whether a user chose the episode too. Otherwise its number can still change with the order of the show. */
val MediaLink.isEpisodeChosen: Boolean get() = chosenAt != null && isNumberFromName != true

/** What happens to the title of a file that has a new name. */
enum class RenamedTitle {
    KEEP,

    /** Kept until the new name is looked up, see [MediaLink.renamedAt]. */
    CHECK,

    /** It has to be found again. */
    FORGET,
}

/** What a scan read about the file of [mediaLinkId]. */
class MediaLinkVersion(
    val mediaLinkId: MediaLinkId,
    val sizeBytes: Long,
    val modifiedAt: Long,
)

/** What [MediaLinkDao.findScannedFiles] returns, the time is null when the file wasn't scanned since it is stored. */
class ScannedFile(
    val id: MediaLinkId,
    val filePath: String?,
    val sizeBytes: Long?,
    val modifiedAt: Long?,
    val renamedAt: Long?,
)

/** The size and time of the file at the last scan, written like [LoudnessCandidate.fileVersion] and null when unknown. */
internal val SCANNED_VERSION: Field<String?> = DSL.concat(MEDIA_LINK.SIZE_BYTES, DSL.inline("-"), MEDIA_LINK.MODIFIED_AT)

/**
 * A file whose title is known without its name, see [MediaLinkDao.registerFile].
 *
 * @property link Its id is only used when there is no record of the path yet.
 * @property additionalEpisodeIds The episodes after [MediaLink.metadataId].
 * @property release The media link in it is replaced with the real one.
 * @property acquisitionId The import that it belongs to, together with [fileIndex].
 */
class FileRegistration(
    val link: MediaLink,
    val additionalEpisodeIds: List<MetadataId> = emptyList(),
    val release: MediaLinkReleaseRow? = null,
    val acquisitionId: AcquisitionId? = null,
    val fileIndex: Int? = null,
)

/** What the name of a file tells about its version, see [MediaLinkDao.updateLabels]. */
class MediaLinkLabels(
    val mediaLinkId: MediaLinkId,
    val extraType: String?,
    val edition: String?,
    val versionLabel: String?,
)

/**
 * The records of files. Those of missing files are only returned by functions that say so. Extras like trailers only
 * have a [MediaLink.rootMetadataId], and are never returned as files of that title.
 */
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
        db.transactionCoroutine { it.dsl().batchInsert(records).execute() }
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
                .and(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS))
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

    /**
     * Links files to other titles. The positions in them and their history stay and belong to the new title.
     *
     * @return false when a file was renamed or removed meanwhile, which isn't changed then.
     */
    suspend fun updateMetadataIds(updateModels: List<MediaLinkMetadataUpdate>): Boolean {
        val updateTime = Clock.System.now()
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            updateModels.map { tx.updateTitle(it, updateTime) }.all { it }
        }
    }

    /** @param movesWatched whether what users have watched in the file was the new title all along. */
    private suspend fun DSLContext.updateTitle(
        update: MediaLinkMetadataUpdate,
        updateTime: Instant,
        movesWatched: Boolean = true,
    ): Boolean {
        val isSameTitle = MEDIA_LINK.METADATA_ID
            .isNotDistinctFrom(update.metadataId)
            .and(MEDIA_LINK.ROOT_METADATA_ID.isNotDistinctFrom(update.rootMetadataId))
        val isChosenShow = MEDIA_LINK.IS_NUMBER_FROM_NAME.isTrue.and(MEDIA_LINK.ROOT_METADATA_ID.eq(update.rootMetadataId))
        val isStillChosen = isSameTitle.or(isChosenShow)
        val episodesBefore = if (update.isChosen) emptyList() else findEpisodeIds(update.mediaLinkId, update.rootMetadataId)
        val isUpdated = update(MEDIA_LINK)
            .set(MEDIA_LINK.METADATA_ID, update.metadataId)
            .set(MEDIA_LINK.ROOT_METADATA_ID, update.rootMetadataId)
            .setNull(MEDIA_LINK.RENAMED_AT)
            .set(MEDIA_LINK.UPDATED_AT, updateTime)
            .set(
                MEDIA_LINK.CHOSEN_AT,
                if (update.isChosen) {
                    DSL.value(updateTime.toEpochMilliseconds())
                } else {
                    DSL.`when`(isStillChosen, MEDIA_LINK.CHOSEN_AT)
                },
            ).set(
                MEDIA_LINK.IS_NUMBER_FROM_NAME,
                if (update.isChosen) {
                    DSL.value(update.isNumberFromName)
                } else {
                    DSL.`when`(isStillChosen, MEDIA_LINK.IS_NUMBER_FROM_NAME)
                },
            ).run { if (update.metadataId == null) this else setNull(MEDIA_LINK.EXTRA_TYPE) }
            .where(MEDIA_LINK.ID.eq(update.mediaLinkId), isAt(update.filePath))
            .awaitFirstOrNull() == 1
        if (!isUpdated) return false
        deleteFrom(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(update.mediaLinkId))
            .awaitFirstOrNull()
        update.additionalEpisodeIds.forEachIndexed { index, episodeId ->
            insertInto(MEDIA_LINK_EPISODE)
                .set(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, update.mediaLinkId)
                .set(MEDIA_LINK_EPISODE.METADATA_ID, episodeId)
                .set(MEDIA_LINK_EPISODE.POSITION, index + 1)
                .awaitFirstOrNull()
        }
        if (update.metadataId != null && movesWatched) {
            update(PLAYBACK_STATE)
                .set(PLAYBACK_STATE.METADATA_ID, update.metadataId)
                .where(PLAYBACK_STATE.MEDIA_LINK_ID.eq(update.mediaLinkId))
                .awaitFirstOrNull()
            updateHistoryTitle(update.mediaLinkId)
            moveWatchedMarks(update.mediaLinkId, episodesBefore, listOf(update.metadataId) + update.additionalEpisodeIds)
        }
        return true
    }

    /** All episodes in the file, none when it isn't one of the show [rootId]. */
    private suspend fun DSLContext.findEpisodeIds(
        mediaLinkId: MediaLinkId,
        rootId: MetadataId?,
    ): List<MetadataId> {
        if (rootId == null) return emptyList()
        val first = select(MEDIA_LINK.METADATA_ID)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId), MEDIA_LINK.ROOT_METADATA_ID.eq(rootId), MEDIA_LINK.METADATA_ID.isNotNull)
            .awaitFirstOrNull()
            ?.value1() ?: return emptyList()
        val others = select(MEDIA_LINK_EPISODE.METADATA_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(mediaLinkId))
        return listOf(first) + others.awaitInto<MetadataId>()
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

    /** Also finds a missing file. Null when the user can't see it. */
    suspend fun findById(
        mediaLinkId: MediaLinkId,
        access: ContentAccess,
    ): MediaLink? {
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.eq(mediaLinkId), access.allowsFile())
            .awaitFirstOrNullInto()
    }

    /** Also finds missing files, but none that the user can't see. */
    suspend fun findByIds(
        mediaLinkIds: List<MediaLinkId>,
        access: ContentAccess = ContentAccess.All,
    ): List<MediaLink> {
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .where(MEDIA_LINK.ID.`in`(mediaLinkIds), access.allowsFile())
            .awaitInto()
    }

    suspend fun findByMetadataId(
        metadataId: MetadataId,
        access: ContentAccess,
    ): List<MediaLink> = findByMetadataIds(listOf(metadataId), access)

    /**
     * Files with several episodes are returned for each of the [ids] they contain, with that one as their
     * [MediaLink.metadataId]. Those that start with an episode come first.
     */
    suspend fun findByMetadataIds(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<MediaLink> {
        if (ids.isEmpty()) return emptyList()
        val links = db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.METADATA_ID.`in`(ids), isPresent(), access.allowsFile())
            .awaitInto<MediaLink>()
        val additional = db
            .select(MEDIA_LINK, MEDIA_LINK_EPISODE.METADATA_ID)
            .from(MEDIA_LINK_EPISODE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
            .where(MEDIA_LINK_EPISODE.METADATA_ID.`in`(ids), isPresent(), access.allowsFile())
            .fetchAsync()
            .await()
            .map { (link, episodeId) -> link.intoType<MediaLink>().copy(metadataId = episodeId) }
        return links + additional
    }

    /** The files of the movies and episodes [ids] that can be played, [inPlayingOrder]. */
    suspend fun findFilesToPlay(
        ids: List<MetadataId>,
        access: ContentAccess,
        userId: UserId?,
    ): List<MediaLink> = inPlayingOrder(findByMetadataIds(ids, access).filter { it.descriptor.isMediaFileLink() }, userId)

    /**
     * Sorts the files of every title by what [userId] most likely wants to play, so that everything plays the same one.
     * Files that failed or are still being processed are only a last resort. Then come the one with the latest position,
     * the one that was played last, those without other episodes and the one with the best picture.
     */
    suspend fun inPlayingOrder(
        files: List<MediaLink>,
        userId: UserId?,
    ): List<MediaLink> {
        val ids = files
            .groupBy(MediaLink::metadataId)
            .values
            .filter { it.size > 1 }
            .flatten()
            .map(MediaLink::id)
            .distinct()
        if (ids.isEmpty()) return files
        val positionedAt = db
            .select(PLAYBACK_STATE.MEDIA_LINK_ID, PLAYBACK_STATE.UPDATED_AT)
            .from(PLAYBACK_STATE)
            .where(PLAYBACK_STATE.USER_ID.eq(userId), PLAYBACK_STATE.MEDIA_LINK_ID.`in`(ids))
            .fetchAsync()
            .await()
            .associate { (id, updatedAt) -> id to updatedAt }
        val lastEntry = DSL.max(PLAYBACK_HISTORY.ID)
        val lastEntries = db
            .select(PLAYBACK_HISTORY.MEDIA_LINK_ID, lastEntry)
            .from(PLAYBACK_HISTORY)
            // Nobody chooses the file that a channel plays.
            .where(PLAYBACK_HISTORY.USER_ID.eq(userId), PLAYBACK_HISTORY.MEDIA_LINK_ID.`in`(ids), PLAYBACK_HISTORY.IS_LIVE.isFalse)
            .groupBy(PLAYBACK_HISTORY.MEDIA_LINK_ID)
            .fetchAsync()
            .await()
            .associate { (id, entry) -> id to entry }
        val withOtherEpisodes = db
            .selectDistinct(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(ids))
            .fetchAsync()
            .await()
            .map { (id) -> id }
            .toSet()
        // The bars of wide movies are often cut off, so the height alone doesn't tell.
        val size = DSL.max(STREAM_ENCODING.WIDTH.times(STREAM_ENCODING.HEIGHT))
        val pictureSizes = db
            .select(STREAM_ENCODING.MEDIA_LINK_ID, size)
            .from(STREAM_ENCODING)
            .where(STREAM_ENCODING.MEDIA_LINK_ID.`in`(ids), STREAM_ENCODING.TYPE.eq(StreamEncodingType.VIDEO))
            .groupBy(STREAM_ENCODING.MEDIA_LINK_ID)
            .fetchAsync()
            .await()
            .associate { (id, size) -> id to size }
        return files.sortedWith(
            compareByDescending<MediaLink> { it.isReady }
                .thenByDescending { positionedAt[it.id] }
                .thenByDescending { lastEntries[it.id] }
                .thenBy { it.id in withOtherEpisodes }
                .thenByDescending { pictureSizes[it.id] }
                // Files of the same title take about the same time, so the larger one has the higher bitrate.
                .thenByDescending(MediaLink::sizeBytes)
                .thenBy(MediaLink::createdAt)
                .thenBy { it.id.value },
        )
    }

    /** The episodes in a file after the one it is linked to. */
    suspend fun findAdditionalEpisodeIds(mediaLinkId: MediaLinkId): List<MetadataId> {
        return db
            .select(MEDIA_LINK_EPISODE.METADATA_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(mediaLinkId))
            .orderBy(MEDIA_LINK_EPISODE.POSITION)
            .awaitInto()
    }

    /** Whether a file of the movie, show or book [titleId] is ready to be played, apart from the file [exceptId]. */
    suspend fun hasOtherReadyFile(
        titleId: MetadataId,
        exceptId: MediaLinkId,
    ): Boolean =
        db
            .selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.ROOT_METADATA_ID.eq(titleId),
                MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name),
                MEDIA_LINK.ID.ne(exceptId),
                isPlayable(ContentAccess.All, libraryId = null),
            ).limit(1)
            .awaitFirstOrNull() != null

    suspend fun findByRootMetadataIds(
        ids: List<MetadataId>,
        access: ContentAccess,
    ): List<MediaLink> {
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(ids), MEDIA_LINK.EXTRA_TYPE.isNull, isPresent(), access.allowsFile())
            .awaitInto()
    }

    /** What is played or read of a title and its parts, in the order of an album or a book. */
    suspend fun findTitleFiles(
        titleId: MetadataId,
        access: ContentAccess,
    ): List<MediaLink> =
        db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .leftJoin(AUDIOBOOK_FILE)
            .on(AUDIOBOOK_FILE.MEDIA_LINK_ID.eq(MEDIA_LINK.ID))
            .leftJoin(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .where(
                MEDIA_LINK.METADATA_ID
                    .eq(titleId)
                    .or(MEDIA_LINK.ROOT_METADATA_ID.eq(titleId))
                    .or(METADATA.PARENT_ID.eq(titleId)),
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                MEDIA_LINK.EXTRA_TYPE.isNull,
                isPresent(),
                access.allowsFile(),
            ).orderBy(METADATA.PARENT_INDEX, METADATA.INDEX, AUDIOBOOK_FILE.PLACE, MEDIA_LINK.FILE_PATH)
            .awaitInto()

    /** The files with an episode of the show [showId] that nobody chose, unless they only chose the show. */
    suspend fun findFilesToRenumber(showId: MetadataId): List<MediaLink> =
        findByRootMetadataIds(listOf(showId), ContentAccess.All)
            .filter { it.metadataId != null && it.descriptor.isMediaFileLink() && !it.isEpisodeChosen }

    /**
     * All files that belong to the show [showId], also those whose episode it doesn't have. Unlike with [findFilesMissingEpisode],
     * those are never files of a show next to it. Extras follow the files around them, only those that were chosen are found.
     */
    suspend fun findFilesOfShow(showId: MetadataId): List<MediaLink> {
        val isIdentified = MEDIA_LINK.ID.`in`(findIdentifiedWithoutEpisode(showId))
        val withoutEpisode = DSL
            .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID)
            .from(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.CODE.eq(ProblemCode.NEEDS_EPISODE.name))
        // A renamed file keeps its old title when its new show doesn't have the episode.
        val isElsewhere = MEDIA_LINK.RENAMED_AT.isNotNull.and(MEDIA_LINK.ID.`in`(withoutEpisode))
        return db
            .selectFrom(MEDIA_LINK)
            .where(
                isIdentified
                    .and(MEDIA_LINK.ROOT_METADATA_ID.isNull.or(MEDIA_LINK.RENAMED_AT.isNotNull))
                    .or(MEDIA_LINK.ROOT_METADATA_ID.eq(showId).andNot(isElsewhere)),
                MEDIA_LINK.EXTRA_TYPE.isNull.or(MEDIA_LINK.CHOSEN_AT.isNotNull),
                isPresent(),
            ).orderBy(MEDIA_LINK.FILE_PATH)
            .awaitInto<MediaLink>()
            .filter { it.descriptor.isMediaFileLink() }
    }

    /**
     * Remembers who has watched the episodes of [files], which are about to be matched again. The episodes of a show stay,
     * unless only the names of files told them.
     *
     * @param isSameShow whether the files get episodes of the same show again.
     */
    suspend fun keepWatched(
        files: Collection<MediaLinkId>,
        isSameShow: Boolean,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            files.chunked(MAX_VALUES).forEach { ids ->
                // What the others have watched is still from their last episode.
                val linked = DSL.select(MEDIA_LINK.ID).from(MEDIA_LINK).where(MEDIA_LINK.ID.`in`(ids), MEDIA_LINK.METADATA_ID.isNotNull)
                tx.deleteFrom(KEPT_WATCHED).where(KEPT_WATCHED.MEDIA_LINK_ID.`in`(linked)).awaitFirstOrNull()
                val isLost = if (isSameShow) METADATA.PROVIDER_ID.eq(FILE_PROVIDER) else DSL.noCondition()
                val episodeCount = DSL
                    .field(DSL.selectCount().from(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(MEDIA_LINK.ID)))
                    .plus(1)
                val first = DSL
                    .select(MEDIA_LINK.ID, DSL.`val`(0), WATCHED_MEDIA.USER_ID, WATCHED_MEDIA.WATCHED_AT, episodeCount)
                    .from(MEDIA_LINK)
                    .join(WATCHED_MEDIA)
                    .on(WATCHED_MEDIA.METADATA_ID.eq(MEDIA_LINK.METADATA_ID))
                    .join(METADATA)
                    .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
                    .where(MEDIA_LINK.ID.`in`(ids), isLost)
                val others = DSL
                    .select(
                        MEDIA_LINK.ID,
                        MEDIA_LINK_EPISODE.POSITION,
                        WATCHED_MEDIA.USER_ID,
                        WATCHED_MEDIA.WATCHED_AT,
                        episodeCount,
                    ).from(MEDIA_LINK_EPISODE)
                    .join(MEDIA_LINK)
                    .on(MEDIA_LINK.ID.eq(MEDIA_LINK_EPISODE.MEDIA_LINK_ID))
                    .join(WATCHED_MEDIA)
                    .on(WATCHED_MEDIA.METADATA_ID.eq(MEDIA_LINK_EPISODE.METADATA_ID))
                    .join(METADATA)
                    .on(METADATA.ID.eq(MEDIA_LINK_EPISODE.METADATA_ID))
                    .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.`in`(ids), isLost)
                for (watched in listOf(first, others)) {
                    tx
                        .insertInto(
                            KEPT_WATCHED,
                            KEPT_WATCHED.MEDIA_LINK_ID,
                            KEPT_WATCHED.POSITION,
                            KEPT_WATCHED.USER_ID,
                            KEPT_WATCHED.WATCHED_AT,
                            KEPT_WATCHED.EPISODE_COUNT,
                        ).select(watched)
                        .awaitFirstOrNull()
                }
            }
        }
    }

    /** Marks [episodeIds], which are in the file [id] now, as watched by those of [keepWatched]. */
    suspend fun restoreWatched(
        id: MediaLinkId,
        episodeIds: List<MetadataId>,
    ) {
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val kept = tx.selectFrom(KEPT_WATCHED).where(KEPT_WATCHED.MEDIA_LINK_ID.eq(id)).awaitInto<KeptWatched>()
            // The name can tell more episodes than the file had before.
            val last = (kept.firstOrNull() ?: return@transactionCoroutine).episodeCount - 1
            episodeIds.forEachIndexed { index, episodeId ->
                for (watched in kept.filter { it.position == minOf(index, last) }) {
                    tx
                        .insertInto(WATCHED_MEDIA)
                        .set(WATCHED_MEDIA.USER_ID, watched.userId)
                        .set(WATCHED_MEDIA.METADATA_ID, episodeId)
                        .set(WATCHED_MEDIA.WATCHED_AT, watched.watchedAt)
                        .onConflictDoNothing()
                        .awaitFirstOrNull()
                }
            }
            tx.deleteFrom(KEPT_WATCHED).where(KEPT_WATCHED.MEDIA_LINK_ID.eq(id)).awaitFirstOrNull()
        }
    }

    /** The file [id] got an episode in another way than by the match that [keepWatched] was called for. */
    suspend fun forgetWatched(id: MediaLinkId) {
        db.deleteFrom(KEPT_WATCHED).where(KEPT_WATCHED.MEDIA_LINK_ID.eq(id)).awaitFirstOrNull()
    }

    /** The extras of the movie or show [titleId], with the subtitles next to them. */
    suspend fun findExtras(
        titleId: MetadataId,
        access: ContentAccess,
    ): List<MediaLink> = findExtras(listOf(titleId), access)

    suspend fun findExtras(
        titleIds: Collection<MetadataId>,
        access: ContentAccess,
    ): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.ROOT_METADATA_ID.`in`(titleIds), MEDIA_LINK.METADATA_ID.isNull, isPresent(), access.allowsFile())
            .awaitInto()

    /** The extras at or below [basePath] that don't belong to [titleId], unless their title was chosen. */
    suspend fun findOtherExtrasWithinPath(
        basePath: String,
        titleId: MetadataId,
    ): List<MediaLink> = findOtherExtras(MEDIA_LINK.FILE_PATH.isWithinPath(basePath), titleId)

    /** The extras whose path starts with [pathStart] that don't belong to [titleId], unless their title was chosen. */
    suspend fun findOtherExtrasStartingWith(
        pathStart: String,
        titleId: MetadataId,
    ): List<MediaLink> = findOtherExtras(startsWithPath(pathStart), titleId)

    private suspend fun findOtherExtras(
        condition: Condition,
        titleId: MetadataId,
    ): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(
                condition,
                MEDIA_LINK.EXTRA_TYPE.isNotNull,
                MEDIA_LINK.CHOSEN_AT.isNull,
                MEDIA_LINK.ROOT_METADATA_ID.isDistinctFrom(titleId),
                isPresent(),
            ).awaitInto()

    /** The movies and shows of the files at or below [basePath], by their paths. */
    suspend fun findTitlesWithinPath(basePath: String): Map<String, MetadataId> =
        findTitlesByPath(MEDIA_LINK.FILE_PATH.isWithinPath(basePath))

    /** The movies and shows of the files whose path starts with [pathStart]. */
    suspend fun findTitlesStartingWith(pathStart: String): Map<String, MetadataId> = findTitlesByPath(startsWithPath(pathStart))

    private fun startsWithPath(pathStart: String): Condition =
        MEDIA_LINK.FILE_PATH.ge(pathStart).and(MEDIA_LINK.FILE_PATH.lt("$pathStart\uFFFF"))

    private suspend fun findTitlesByPath(condition: Condition): Map<String, MetadataId> =
        db
            .select(MEDIA_LINK.FILE_PATH, MEDIA_LINK.ROOT_METADATA_ID)
            .from(MEDIA_LINK)
            .where(
                condition,
                MEDIA_LINK.EXTRA_TYPE.isNull,
                MEDIA_LINK.ROOT_METADATA_ID.isNotNull,
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                isPresent(),
            ).fetchAsync()
            .await()
            .associate { (path, titleId) -> path!! to titleId!! }

    /** A library with files of the movie or show [titleId] that the user can see. */
    suspend fun findLibraryId(
        titleId: MetadataId,
        access: ContentAccess,
    ): LibraryId? {
        return db
            .select(DIRECTORY.LIBRARY_ID)
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(
                MEDIA_LINK.METADATA_ID.eq(titleId).or(MEDIA_LINK.ROOT_METADATA_ID.eq(titleId)),
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                MEDIA_LINK.EXTRA_TYPE.isNull,
                isPresent(),
                access.allowsFile(),
            ).orderBy(DIRECTORY.LIBRARY_ID)
            .limit(1)
            .awaitFirstOrNullInto()
    }

    /** The files that were identified as the show [showId], which doesn't have their episode. */
    private suspend fun findIdentifiedWithoutEpisode(showId: MetadataId): Select<Record1<MediaLinkId?>> {
        val remoteId: String? = db
            .select(METADATA.REMOTE_ID)
            .from(METADATA)
            .where(METADATA.ID.eq(showId))
            .awaitFirstOrNullInto()
        return DSL
            .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID)
            .from(MEDIA_LINK_PROBLEM)
            .where(
                MEDIA_LINK_PROBLEM.CODE.eq(ProblemCode.NEEDS_EPISODE.name),
                MEDIA_LINK_PROBLEM.MESSAGE.endsWith(missingEpisodeSuffix(remoteId ?: showId.value)),
            )
    }

    /**
     * Unlinked or renamed files whose episode the metadata of the show [showId] didn't contain. They are next to its
     * other files, or were identified as this show, which can be without any other file.
     */
    suspend fun findFilesMissingEpisode(showId: MetadataId): List<MediaLink> {
        val identified = findIdentifiedWithoutEpisode(showId)
        val showFiles = MEDIA_LINK.`as`("show_files")
        val seasonFolder = DIRECTORY.`as`("season_folder")
        return db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(MEDIA_LINK.METADATA_ID.isNull.or(MEDIA_LINK.RENAMED_AT.isNotNull), isPresent())
            .and(
                MEDIA_LINK.ID.`in`(
                    DSL
                        .select(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID)
                        .from(MEDIA_LINK_PROBLEM)
                        .where(MEDIA_LINK_PROBLEM.CODE.eq(ProblemCode.NEEDS_EPISODE.name)),
                ),
            ).and(
                DIRECTORY.PARENT_ID
                    .`in`(
                        DSL
                            .select(seasonFolder.PARENT_ID)
                            .from(showFiles)
                            .join(seasonFolder)
                            .on(seasonFolder.ID.eq(showFiles.DIRECTORY_ID))
                            .where(showFiles.ROOT_METADATA_ID.eq(showId)),
                    ).or(MEDIA_LINK.ID.`in`(identified)),
            ).awaitInto()
    }

    /**
     * Makes analyzed files ready again that nothing works on. Earlier versions took the state away while they refreshed
     * a title, and could end before they gave it back.
     */
    suspend fun restoreReadyStates() {
        db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.READY.name)
            .set(MEDIA_LINK.LIFECYCLE_UPDATED_AT, System.currentTimeMillis())
            .where(
                MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.MATCHED.name),
                MEDIA_LINK.METADATA_ID.isNotNull,
                MEDIA_LINK.ID.`in`(DSL.select(STREAM_ENCODING.MEDIA_LINK_ID).from(STREAM_ENCODING)),
                hasOpenJob().not(),
            ).awaitFirstOrNull()
    }

    /** Files with episodes of the show [showId] that were only known from their names, see [FILE_PROVIDER]. */
    suspend fun findFilesWithOwnEpisode(showId: MetadataId): List<MediaLink> =
        db
            .select(MEDIA_LINK)
            .from(MEDIA_LINK)
            .join(METADATA)
            .on(METADATA.ID.eq(MEDIA_LINK.METADATA_ID))
            .where(METADATA.ROOT_ID.eq(showId), METADATA.PROVIDER_ID.eq(FILE_PROVIDER), isPresent())
            .awaitInto()

    /**
     * The files at or below [basePath] whose new name wasn't looked up, although nothing works on that. Those with an
     * episode that their new show doesn't have are left out, only new metadata can help them.
     */
    suspend fun findIdsToLookUp(basePath: String): Set<MediaLinkId> =
        db
            .select(MEDIA_LINK.ID)
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.FILE_PATH.isWithinPath(basePath),
                isPresent(),
                MEDIA_LINK.RENAMED_AT.isNotNull,
                MEDIA_LINK.METADATA_ID.isNotNull,
                hasProblem(listOf(ProblemCode.NEEDS_EPISODE)).not(),
                hasOpenJob(JOB.STAGE.eq(Stage.IDENTIFY.name)).not(),
            ).awaitInto<MediaLinkId>()
            .toSet()

    /** Those of the files [ids] that nothing is about to look up. */
    suspend fun findIdsNotLookedUp(ids: Collection<MediaLinkId>): Set<MediaLinkId> =
        ids
            .chunked(MAX_VALUES)
            .flatMap {
                db
                    .select(MEDIA_LINK.ID)
                    .from(MEDIA_LINK)
                    .where(MEDIA_LINK.ID.`in`(it), hasOpenJob(JOB.STAGE.eq(Stage.IDENTIFY.name)).not())
                    .awaitInto<MediaLinkId>()
            }.toSet()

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

    /** Whether the movie, show, season or episode [titleId] has media files at or below [basePath], also missing ones. */
    suspend fun hasMedia(
        basePath: String,
        titleId: MetadataId,
    ): Boolean {
        val children = DSL.select(METADATA.ID).from(METADATA).where(METADATA.PARENT_ID.eq(titleId))
        val filesWithMore = DSL
            .select(MEDIA_LINK_EPISODE.MEDIA_LINK_ID)
            .from(MEDIA_LINK_EPISODE)
            .where(MEDIA_LINK_EPISODE.METADATA_ID.eq(titleId).or(MEDIA_LINK_EPISODE.METADATA_ID.`in`(children)))
        return db
            .selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.FILE_PATH.isWithinPath(basePath),
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                DSL.or(
                    MEDIA_LINK.METADATA_ID.eq(titleId),
                    MEDIA_LINK.ROOT_METADATA_ID.eq(titleId),
                    MEDIA_LINK.METADATA_ID.`in`(children),
                    MEDIA_LINK.ID.`in`(filesWithMore),
                ),
            ).limit(1)
            .awaitFirstOrNull() != null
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

    /** Whether a file has an open problem of the kind [code], also when it is missing. */
    suspend fun hasProblem(
        mediaLinkId: MediaLinkId,
        code: ProblemCode,
    ): Boolean = db.fetchCountAsync(MEDIA_LINK, MEDIA_LINK.ID.eq(mediaLinkId).and(hasProblem(listOf(code)))) > 0

    suspend fun findProblemMessage(
        mediaLinkId: MediaLinkId,
        code: ProblemCode,
    ): String? =
        db
            .select(MEDIA_LINK_PROBLEM.MESSAGE)
            .from(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.eq(mediaLinkId), MEDIA_LINK_PROBLEM.CODE.eq(code.name))
            .orderBy(MEDIA_LINK_PROBLEM.LAST_AT.desc())
            .limit(1)
            .awaitFirstOrNull()
            ?.value1()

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

    /** Like [findByBasePath] with the little that a scan compares, as a library can have very many files. */
    suspend fun findScannedFiles(basePath: String): List<ScannedFile> =
        db
            .select(
                MEDIA_LINK.ID,
                MEDIA_LINK.FILE_PATH,
                MEDIA_LINK.SIZE_BYTES,
                MEDIA_LINK.MODIFIED_AT,
                MEDIA_LINK.RENAMED_AT,
            ).from(MEDIA_LINK)
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(basePath), isPresent())
            .fetchAsync()
            .await()
            .map { (id, filePath, sizeBytes, modifiedAt, renamedAt) ->
                ScannedFile(id!!, filePath, sizeBytes, modifiedAt, renamedAt)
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

    /** Also those of missing files. */
    suspend fun findKnownFilePaths(): List<String> =
        db
            .select(MEDIA_LINK.FILE_PATH)
            .from(MEDIA_LINK)
            .where(length(MEDIA_LINK.FILE_PATH).greaterThan(0))
            .awaitInto()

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

    /** Its movie or episodes count as deleted as long as they have no other file. */
    suspend fun deleteById(id: MediaLinkId): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.rememberDeleted(listOf(id), Clock.System.now())
            tx.deleteFrom(MEDIA_LINK).where(MEDIA_LINK.ID.eq(id)).awaitFirstOrNull() == 1
        }

    /**
     * Set the lifecycle state for [mediaLinkId]. Optionally clears or sets the
     * `lifecycle_error` column. Stamps `lifecycle_updated_at` with the current
     * epoch millis.
     *
     * @param filePath nothing is changed when the file isn't there anymore, null when its name doesn't matter.
     */
    suspend fun setLifecycleState(
        mediaLinkId: MediaLinkId,
        state: LifecycleState,
        filePath: String? = null,
    ): Boolean {
        val now = System.currentTimeMillis()
        val rows = db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.LIFECYCLE_STATE, state.name)
            .set(MEDIA_LINK.LIFECYCLE_UPDATED_AT, now)
            .set(MEDIA_LINK.UPDATED_AT, Clock.System.now())
            .where(MEDIA_LINK.ID.eq(mediaLinkId), isAt(filePath))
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

    /** Other records of any kind that can lead to the same file as [link], by its name or version. */
    suspend fun findPossiblySameFile(link: MediaLink): List<MediaLink> =
        findPossiblySameFile(link.filePath ?: return emptyList(), link.sizeBytes, link.modifiedAt).filter { it.id != link.id }

    /** The same for a file that can have no record of its own. */
    suspend fun findPossiblySameFile(
        path: String,
        sizeBytes: Long?,
        modifiedAt: Long?,
    ): List<MediaLink> {
        val name = path.substringAfterLast('/').substringAfterLast('\\')
        val isSameVersion = if ((sizeBytes ?: 0) == 0L || modifiedAt == null) {
            DSL.falseCondition()
        } else {
            MEDIA_LINK.SIZE_BYTES
                .eq(sizeBytes)
                .and(MEDIA_LINK.MODIFIED_AT.between(modifiedAt - TIME_PRECISION, modifiedAt + TIME_PRECISION))
        }
        return db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL),
                isSameVersion.or(MEDIA_LINK.FILE_PATH.endsWith(name)),
            ).awaitInto()
    }

    /** Records of any kind, also of missing files, with this size or name. Size counts for renamed files and hard links. */
    suspend fun findByNameOrSize(
        name: String,
        sizeBytes: Long,
    ): List<MediaLink> {
        val hasSize = if (sizeBytes == 0L) DSL.falseCondition() else MEDIA_LINK.SIZE_BYTES.eq(sizeBytes)
        return db
            .selectFrom(MEDIA_LINK)
            .where(MEDIA_LINK.TYPE.eq(MediaLinkType.LOCAL), hasSize.or(MEDIA_LINK.FILE_PATH.endsWith(name)))
            .awaitInto()
    }

    /** The movie or episodes that an import has put, or is about to put, at [path]. Empty when there was none. */
    suspend fun findImportedTitleIds(path: String): List<MetadataId> {
        val ids = AcquisitionDao(db).findFileByTarget(path)?.metadataIds ?: return emptyList()
        // Titles can have been removed since.
        val existing = db
            .select(METADATA.ID)
            .from(METADATA)
            .where(METADATA.ID.`in`(ids))
            .awaitInto<MetadataId>()
            .toSet()
        return ids.takeIf { existing.containsAll(it) }.orEmpty()
    }

    /** Whether an import, and not the name of the file, told the title of [link]. */
    suspend fun hasImportedTitle(link: MediaLink): Boolean {
        val titleId = link.metadataId ?: return false
        val hasRelease = db
            .selectOne()
            .from(MEDIA_LINK_RELEASE)
            .where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(link.id))
            .awaitFirstOrNull() != null
        return hasRelease || link.filePath?.let { titleId in findImportedTitleIds(it) } == true
    }

    /** The files that are taken away for a moment, until the import has put a new one at the same path. */
    suspend fun findPathsBeingReplaced(): List<String> =
        db
            .select(ACQUISITION_FILE.TARGET_PATH)
            .from(ACQUISITION_FILE)
            .join(ACQUISITION)
            .on(ACQUISITION.ID.eq(ACQUISITION_FILE.ACQUISITION_ID))
            .where(
                ACQUISITION_FILE.TARGET_PATH.isNotNull,
                ACQUISITION_FILE.STEP.`in`(REPLACING_STEPS),
                ACQUISITION.STATE.notIn(AcquisitionState.entries.filter { it.isFinal }),
            ).awaitInto()

    /** The files that are still in the recycle bin, because the server was stopped while they were exchanged. */
    suspend fun findPathsToRestore(): List<String> =
        db
            .select(MEDIA_LINK.FILE_PATH)
            .from(MEDIA_LINK)
            .join(RECYCLED_FILE)
            .on(RECYCLED_FILE.MEDIA_LINK_ID.eq(MEDIA_LINK.ID))
            .where(
                RECYCLED_FILE.ORIGINAL_PATH.eq(MEDIA_LINK.FILE_PATH),
                // Otherwise the record describes the new file.
                RECYCLED_FILE.SIZE_BYTES.eq(MEDIA_LINK.SIZE_BYTES),
            ).awaitInto()

    /** Imported videos that nothing analyzes, because the server was stopped right after they were added. */
    suspend fun findImportedWithoutJob(): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.MATCHED.name),
                MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS),
                isPresent(),
                MEDIA_LINK.ID.`in`(
                    DSL
                        .select(ACQUISITION_FILE.MEDIA_LINK_ID)
                        .from(ACQUISITION_FILE)
                        .where(ACQUISITION_FILE.MEDIA_LINK_ID.isNotNull),
                ),
            ).andNot(hasOpenJob())
            .awaitInto()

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

    /** The files of [ids] exist again. Those that weren't processed get another chance. */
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
                MEDIA_LINK.FILE_PATH.isWithinPath(folder),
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
        db.transactionCoroutine { it.dsl().batch(updates).execute() }
    }

    /** A file that became an extra, or isn't one anymore, forgets its title. Its position belonged to that. */
    suspend fun updateLabels(links: List<MediaLinkLabels>) {
        if (links.isEmpty()) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            links.forEach { link ->
                val isMatched = tx
                    .update(MEDIA_LINK)
                    .setNull(MEDIA_LINK.METADATA_ID)
                    .setNull(MEDIA_LINK.ROOT_METADATA_ID)
                    .setNull(MEDIA_LINK.RENAMED_AT)
                    .setNull(MEDIA_LINK.CHOSEN_AT)
                    .setNull(MEDIA_LINK.IS_NUMBER_FROM_NAME)
                    .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.NEW.name)
                    .set(MEDIA_LINK.EXTRA_TYPE, link.extraType)
                    .where(
                        MEDIA_LINK.ID.eq(link.mediaLinkId),
                        if (link.extraType == null) MEDIA_LINK.EXTRA_TYPE.isNotNull else MEDIA_LINK.EXTRA_TYPE.isNull,
                    ).awaitFirstOrNull() == 1
                if (isMatched) tx.forgetTitle(link.mediaLinkId)
                tx
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.EXTRA_TYPE, link.extraType)
                    .set(MEDIA_LINK.EDITION, link.edition)
                    .set(MEDIA_LINK.VERSION_LABEL, link.versionLabel)
                    .where(MEDIA_LINK.ID.eq(link.mediaLinkId))
                    .awaitFirstOrNull()
            }
        }
    }

    private suspend fun DSLContext.forgetTitle(mediaLinkId: MediaLinkId) {
        deleteFrom(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(mediaLinkId)).awaitFirstOrNull()
        deleteFrom(PLAYBACK_STATE).where(PLAYBACK_STATE.MEDIA_LINK_ID.eq(mediaLinkId)).awaitFirstOrNull()
        deleteFrom(MEDIA_LINK_PROBLEM)
            .where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.eq(mediaLinkId), MEDIA_LINK_PROBLEM.STAGE.eq(Stage.IDENTIFY.name))
            .awaitFirstOrNull()
    }

    /**
     * Another file took the place of the old one. The title and positions stay, everything read from it is forgotten. Somebody who
     * does that with a file that the server has downloaded wants to keep the new one, see [MediaLink.exchangedAt].
     *
     * @return false when it's known already, like from an import that ended during the scan.
     */
    suspend fun replaceFile(version: MediaLinkVersion): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val isOther = !tx.hasVersion(version)
            if (isOther) {
                val isOfServer = tx.isFromServer(version.mediaLinkId)
                tx.replaceFile(version)
                if (isOfServer) {
                    tx
                        .update(MEDIA_LINK)
                        .set(MEDIA_LINK.EXCHANGED_AT, System.currentTimeMillis())
                        .where(MEDIA_LINK.ID.eq(version.mediaLinkId))
                        .awaitFirstOrNull()
                }
            }
            isOther
        }

    private suspend fun DSLContext.isFromServer(id: MediaLinkId): Boolean =
        selectOne()
            .from(MEDIA_LINK_RELEASE)
            .where(
                MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(id),
                MEDIA_LINK_RELEASE.ORIGIN.`in`(ReleaseOrigin.IMPORTED, ReleaseOrigin.PRESENT),
            ).awaitFirstOrNull() != null

    private suspend fun DSLContext.hasVersion(version: MediaLinkVersion): Boolean =
        selectOne()
            .from(MEDIA_LINK)
            .where(
                MEDIA_LINK.ID.eq(version.mediaLinkId),
                MEDIA_LINK.SIZE_BYTES.eq(version.sizeBytes),
                MEDIA_LINK.MODIFIED_AT.eq(version.modifiedAt),
            ).awaitFirstOrNull() != null

    private suspend fun DSLContext.replaceFile(version: MediaLinkVersion) {
        if (!hasVersion(version)) {
            deleteFrom(DETECTED_MARKER).where(DETECTED_MARKER.MEDIA_LINK_ID.eq(version.mediaLinkId)).awaitFirstOrNull()
            deleteFrom(MARKER_SCAN).where(MARKER_SCAN.MEDIA_LINK_ID.eq(version.mediaLinkId)).awaitFirstOrNull()
            // The same qualities are wanted of the new file, see PreparedVersionDao.requeue.
            update(PREPARED_VERSION)
                .set(PREPARED_VERSION.STATE, PreparedVersionState.QUEUED)
                .setNull(PREPARED_VERSION.PROBLEM)
                .setNull(PREPARED_VERSION.FILE_VERSION)
                .setNull(PREPARED_VERSION.SIZE_BYTES)
                .where(PREPARED_VERSION.MEDIA_LINK_ID.eq(version.mediaLinkId))
                .awaitFirstOrNull()
        }
        deleteFrom(STREAM_ENCODING).where(STREAM_ENCODING.MEDIA_LINK_ID.eq(version.mediaLinkId)).awaitFirstOrNull()
        deleteFrom(MEDIA_LINK_RELEASE).where(MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(version.mediaLinkId)).awaitFirstOrNull()
        update(MEDIA_LINK)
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

    /**
     * Adds an imported file with its title. A record of the same path stays with its id, positions and watched state,
     * whether it's from a scan that found the file first or from the file that was there before. When that one had another
     * title, its record is removed, as nobody has watched the new title with it.
     *
     * The release, the step of the import and the state of its episodes are saved together with it. Doing it again
     * changes nothing but that the file is analyzed once more.
     *
     * @return the record as it is now, with the state MATCHED.
     */
    suspend fun registerFile(file: FileRegistration): MediaLink {
        val link = file.link
        val path = requireNotNull(link.filePath)
        val now = Clock.System.now()
        return db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val found = tx.selectFrom(MEDIA_LINK).where(MEDIA_LINK.FILE_PATH.eq(path)).awaitFirstOrNullInto<MediaLink>()
            // A scan can have read the new file already, and guessed its title.
            val isOtherFile = found?.sizeBytes != null && found.modifiedAt != null &&
                !tx.hasVersion(MediaLinkVersion(found.id, requireNotNull(link.sizeBytes), requireNotNull(link.modifiedAt)))
            val hasOtherTitle = isOtherFile && found.metadataId != null && found.metadataId != link.metadataId
            if (hasOtherTitle) tx.removeReplaced(found)
            val present = found?.id?.takeUnless { hasOtherTitle }
            val id = present ?: link.id
            if (present == null) {
                val new = link.copy(metadataId = null, rootMetadataId = null, chosenAt = null)
                tx.insertInto(MEDIA_LINK).set(MediaLinkRecord(new)).awaitFirst()
            } else {
                tx.replaceFile(MediaLinkVersion(id, requireNotNull(link.sizeBytes), requireNotNull(link.modifiedAt)))
                tx.deleteFrom(MEDIA_LINK_PROBLEM).where(MEDIA_LINK_PROBLEM.MEDIA_LINK_ID.eq(id)).awaitFirstOrNull()
            }
            val title = MediaLinkMetadataUpdate(id, link.metadataId, link.rootMetadataId, file.additionalEpisodeIds)
            tx.updateTitle(title, now, movesWatched = !isOtherFile)
            tx
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.MATCHED.name)
                .set(MEDIA_LINK.LIFECYCLE_UPDATED_AT, now.toEpochMilliseconds())
                .set(MEDIA_LINK.DIRECTORY_ID, link.directoryId)
                .set(MEDIA_LINK.EDITION, link.edition)
                .set(MEDIA_LINK.VERSION_LABEL, link.versionLabel)
                .setNull(MEDIA_LINK.MISSING_SINCE)
                .setNull(MEDIA_LINK.EXCHANGED_AT)
                .where(MEDIA_LINK.ID.eq(id))
                .awaitFirstOrNull()
            file.release?.let { release ->
                tx.insertInto(MEDIA_LINK_RELEASE).set(MediaLinkReleaseRecord(release.copy(mediaLinkId = id))).awaitFirstOrNull()
            }
            if (file.acquisitionId != null && file.fileIndex != null) {
                tx.finishRegistration(file.acquisitionId, file.fileIndex, id, listOfNotNull(link.metadataId) + file.additionalEpisodeIds)
            }
            tx
                .selectFrom(MEDIA_LINK)
                .where(MEDIA_LINK.ID.eq(id))
                .awaitInto<MediaLink>()
                .single()
        }
    }

    /** Its positions go to another file with the same titles, and its history stays without a file. */
    private suspend fun DSLContext.removeReplaced(link: MediaLink) {
        val links = MediaLinkDao(this)
        val episodes = links.findAdditionalEpisodeIds(link.id)
        val other = selectFrom(MEDIA_LINK)
            .where(
                MEDIA_LINK.METADATA_ID.eq(link.metadataId),
                MEDIA_LINK.ID.ne(link.id),
                MEDIA_LINK.DESCRIPTOR.eq(link.descriptor),
                isPresent(),
            ).awaitInto<MediaLink>()
            .firstOrNull { links.findAdditionalEpisodeIds(it.id) == episodes }
        if (other != null) movePositions(link.id, other.id, link.metadataId)
        deleteFrom(MEDIA_LINK).where(MEDIA_LINK.ID.eq(link.id)).awaitFirstOrNull()
    }

    private suspend fun DSLContext.finishRegistration(
        acquisitionId: AcquisitionId,
        fileIndex: Int,
        mediaLinkId: MediaLinkId,
        titleIds: List<MetadataId>,
    ) {
        update(ACQUISITION_FILE)
            .set(ACQUISITION_FILE.STEP, ImportStep.REGISTERED)
            .set(ACQUISITION_FILE.MEDIA_LINK_ID, mediaLinkId)
            .where(ACQUISITION_FILE.ACQUISITION_ID.eq(acquisitionId), ACQUISITION_FILE.FILE_INDEX.eq(fileIndex))
            .awaitFirstOrNull()
        update(ACQUISITION_ITEM)
            .set(ACQUISITION_ITEM.STATE, AcquisitionItemState.IMPORTED)
            .where(ACQUISITION_ITEM.ACQUISITION_ID.eq(acquisitionId), ACQUISITION_ITEM.METADATA_ID.`in`(titleIds))
            .awaitFirstOrNull()
    }

    /**
     * The file of [link] is now the one that a scan found as [new].
     *
     * @return false when the record was changed or removed meanwhile.
     */
    suspend fun moveFile(
        link: MediaLink,
        new: MediaLink,
        title: RenamedTitle,
    ): Boolean =
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            val update = tx
                .update(MEDIA_LINK)
                .set(MEDIA_LINK.FILE_PATH, new.filePath)
                .set(MEDIA_LINK.DIRECTORY_ID, new.directoryId)
                .set(MEDIA_LINK.MODIFIED_AT, new.modifiedAt)
                .set(MEDIA_LINK.EDITION, new.edition)
                .set(MEDIA_LINK.VERSION_LABEL, new.versionLabel)
                // Those with a title were matched with it by hand.
                .set(MEDIA_LINK.EXTRA_TYPE, new.extraType.takeIf { title == RenamedTitle.FORGET })
                .set(MEDIA_LINK.UPDATED_AT, Clock.System.now())
                .setNull(MEDIA_LINK.MISSING_SINCE)
            val withTitle = when (title) {
                RenamedTitle.KEEP -> {
                    update.set(MEDIA_LINK.LIFECYCLE_STATE, retriedState())
                }

                RenamedTitle.CHECK -> {
                    // It can be played with the old title until then.
                    val state = DSL
                        .`when`(MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.READY.name), LifecycleState.READY.name)
                        .otherwise(LifecycleState.NEW.name)
                    update
                        .set(MEDIA_LINK.RENAMED_AT, System.currentTimeMillis())
                        .set(MEDIA_LINK.LIFECYCLE_STATE, state)
                }

                RenamedTitle.FORGET -> {
                    update
                        .setNull(MEDIA_LINK.METADATA_ID)
                        .setNull(MEDIA_LINK.ROOT_METADATA_ID)
                        .setNull(MEDIA_LINK.RENAMED_AT)
                        .setNull(MEDIA_LINK.CHOSEN_AT)
                        .setNull(MEDIA_LINK.IS_NUMBER_FROM_NAME)
                        .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.NEW.name)
                }
            }
            val isMoved = withTitle
                .where(MEDIA_LINK.ID.eq(link.id), MEDIA_LINK.FILE_PATH.eq(link.filePath))
                .awaitFirstOrNull() == 1
            if (isMoved && title == RenamedTitle.FORGET) {
                tx.deleteFrom(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(link.id)).awaitFirstOrNull()
                if (new.extraType != null) tx.forgetTitle(link.id)
            }
            isMoved
        }

    /**
     * Give the title, the positions and the history of [old] to its copy [new], then remove [old].
     * Users with positions in both keep the later one.
     *
     * @param oldTitle what happens to the title of [old] with the name of [new].
     */
    suspend fun mergeInto(
        old: MediaLinkId,
        new: MediaLinkId,
        oldTitle: RenamedTitle,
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
            val keepsTitle = from.metadataId != null && when (oldTitle) {
                // The title of the older file is the one that users know, and may have chosen.
                RenamedTitle.KEEP -> to.metadataId == null || to.createdAt > from.createdAt

                RenamedTitle.CHECK -> to.metadataId == null || MediaLinkDao(tx).hasProblem(new, ProblemCode.UNCERTAIN_MATCH)

                RenamedTitle.FORGET -> false
            }
            val title = if (keepsTitle) from else to
            val renamedAt = if (oldTitle == RenamedTitle.CHECK) System.currentTimeMillis() else null
            if (title === from && (from.metadataId != to.metadataId || renamedAt != null)) {
                tx
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.METADATA_ID, from.metadataId)
                    .set(MEDIA_LINK.ROOT_METADATA_ID, from.rootMetadataId)
                    .set(MEDIA_LINK.RENAMED_AT, renamedAt)
                    .set(MEDIA_LINK.CHOSEN_AT, from.chosenAt)
                    .set(MEDIA_LINK.IS_NUMBER_FROM_NAME, from.isNumberFromName)
                    .setNull(MEDIA_LINK.EXTRA_TYPE)
                    .set(MEDIA_LINK.LIFECYCLE_STATE, LifecycleState.NEW.name)
                    .where(MEDIA_LINK.ID.eq(new))
                    .awaitFirstOrNull()
            } else if (title === from && from.chosenAt != null && to.chosenAt == null) {
                // Both have the same title, but a person has only confirmed it for the old file.
                tx
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.CHOSEN_AT, from.chosenAt)
                    .set(MEDIA_LINK.IS_NUMBER_FROM_NAME, from.isNumberFromName)
                    .where(MEDIA_LINK.ID.eq(new))
                    .awaitFirstOrNull()
            }
            if (title === from) {
                tx.deleteFrom(MEDIA_LINK_EPISODE).where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(new)).awaitFirstOrNull()
                tx
                    .update(MEDIA_LINK_EPISODE)
                    .set(MEDIA_LINK_EPISODE.MEDIA_LINK_ID, new)
                    .where(MEDIA_LINK_EPISODE.MEDIA_LINK_ID.eq(old))
                    .awaitFirstOrNull()
            }
            tx.movePositions(old, new, title.metadataId)
            tx
                .update(AUDIOBOOK_STATE)
                .set(AUDIOBOOK_STATE.MEDIA_LINK_ID, new)
                .where(AUDIOBOOK_STATE.MEDIA_LINK_ID.eq(old))
                .awaitFirstOrNull()
            title.metadataId?.let { tx.moveAudiobookStates(new, it) }
            tx
                .update(DOWNLOADED_SUBTITLE)
                .set(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID, new)
                .where(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID.eq(old))
                .awaitFirstOrNull()
            tx
                .update(READING_STATE)
                .set(READING_STATE.MEDIA_LINK_ID, new)
                .where(READING_STATE.MEDIA_LINK_ID.eq(old))
                .awaitFirstOrNull()
            title.metadataId?.let { tx.moveReadingStates(new, it) }
            tx.movePreparedVersions(old, new)
            if (from.exchangedAt != null && to.exchangedAt == null) {
                tx
                    .update(MEDIA_LINK)
                    .set(MEDIA_LINK.EXCHANGED_AT, from.exchangedAt)
                    .where(MEDIA_LINK.ID.eq(new))
                    .awaitFirstOrNull()
            }
            val keptOfNew = KEPT_WATCHED.`as`("kept_of_new")
            tx
                .update(KEPT_WATCHED)
                .set(KEPT_WATCHED.MEDIA_LINK_ID, new)
                .where(
                    KEPT_WATCHED.MEDIA_LINK_ID.eq(old),
                    DSL.notExists(DSL.selectOne().from(keptOfNew).where(keptOfNew.MEDIA_LINK_ID.eq(new))),
                ).awaitFirstOrNull()
            tx.moveRelease(old, new)
            tx.deleteFrom(MEDIA_LINK).where(MEDIA_LINK.ID.eq(old)).awaitFirstOrNull() == 1
        }

    /** The file [id] is one of [bookId] now. Users who have read that already keep their progress in it. */
    private suspend fun DSLContext.moveReadingStates(
        id: MediaLinkId,
        bookId: MetadataId,
    ) {
        val other = READING_STATE.`as`("other_state")
        update(READING_STATE)
            .set(READING_STATE.METADATA_ID, bookId)
            .where(
                READING_STATE.MEDIA_LINK_ID.eq(id),
                READING_STATE.METADATA_ID.ne(bookId),
                DSL.notExists(
                    DSL
                        .selectOne()
                        .from(other)
                        .where(other.USER_ID.eq(READING_STATE.USER_ID), other.METADATA_ID.eq(bookId)),
                ),
            ).awaitFirstOrNull()
    }

    /** Except those that [new] has in the same quality. */
    private suspend fun DSLContext.movePreparedVersions(
        old: MediaLinkId,
        new: MediaLinkId,
    ) {
        val existing = PREPARED_VERSION.`as`("existing")
        update(PREPARED_VERSION)
            .set(PREPARED_VERSION.MEDIA_LINK_ID, new)
            .where(
                PREPARED_VERSION.MEDIA_LINK_ID.eq(old),
                DSL.notExists(
                    DSL.selectOne().from(existing).where(
                        existing.MEDIA_LINK_ID.eq(new),
                        existing.HEIGHT.eq(PREPARED_VERSION.HEIGHT),
                        existing.BITRATE.eq(PREPARED_VERSION.BITRATE),
                    ),
                ),
            ).awaitFirstOrNull()
    }

    /** It's the same file, so what is known about its release stays, unless an import has saved it for [new] already. */
    private suspend fun DSLContext.moveRelease(
        old: MediaLinkId,
        new: MediaLinkId,
    ) {
        val existing = MEDIA_LINK_RELEASE.`as`("existing_release")
        update(MEDIA_LINK_RELEASE)
            .set(MEDIA_LINK_RELEASE.MEDIA_LINK_ID, new)
            .where(
                MEDIA_LINK_RELEASE.MEDIA_LINK_ID.eq(old),
                DSL.notExists(DSL.selectOne().from(existing).where(existing.MEDIA_LINK_ID.eq(new))),
            ).awaitFirstOrNull()
        update(ACQUISITION_FILE)
            .set(ACQUISITION_FILE.MEDIA_LINK_ID, new)
            .where(ACQUISITION_FILE.MEDIA_LINK_ID.eq(old))
            .awaitFirstOrNull()
        update(RECYCLED_FILE)
            .set(RECYCLED_FILE.MEDIA_LINK_ID, new)
            .where(RECYCLED_FILE.MEDIA_LINK_ID.eq(old))
            .awaitFirstOrNull()
    }

    /**
     * Give the positions and the history of [old] to [new], users with positions in both keep the later one.
     * Those in audiobooks stay, the files of a book are its parts and not versions of it.
     *
     * @return false when the files don't have the same movie or episodes.
     */
    suspend fun movePositions(
        old: MediaLinkId,
        new: MediaLinkId,
    ): Boolean {
        val titleId = findById(old)?.metadataId ?: return false
        if (findById(new)?.metadataId != titleId || findAdditionalEpisodeIds(old) != findAdditionalEpisodeIds(new)) return false
        db.transactionCoroutine { it.dsl().movePositions(old, new, titleId) }
        return true
    }

    /** Those that were found for [old] by a provider, as it's replaced by [new] with the same title. */
    suspend fun moveDownloadedSubtitles(
        old: MediaLinkId,
        new: MediaLinkId,
    ) {
        db
            .update(DOWNLOADED_SUBTITLE)
            .set(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID, new)
            .where(DOWNLOADED_SUBTITLE.MEDIA_LINK_ID.eq(old))
            .awaitFirstOrNull()
    }

    /** A person had chosen the title of the file before it was restored. */
    suspend fun setChosen(
        id: MediaLinkId,
        at: Long,
        isNumberFromName: Boolean? = null,
    ) {
        db
            .update(MEDIA_LINK)
            .set(MEDIA_LINK.CHOSEN_AT, at)
            .set(MEDIA_LINK.IS_NUMBER_FROM_NAME, isNumberFromName)
            .where(MEDIA_LINK.ID.eq(id))
            .awaitFirstOrNull()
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
        update(PLAYBACK_HISTORY)
            .set(PLAYBACK_HISTORY.MEDIA_LINK_ID, new)
            .where(PLAYBACK_HISTORY.MEDIA_LINK_ID.eq(old))
            .awaitFirstOrNull()
        if (metadataId != null) updateHistoryTitle(new)
    }

    /** Like [deleteById]. Returns the ids of the removed files, those that exist again are kept. */
    suspend fun deleteMissing(ids: List<MediaLinkId>): List<MediaLinkId> =
        ids.chunked(MAX_VALUES).flatMap { chunk ->
            db.transactionCoroutine { configuration ->
                val tx = configuration.dsl()
                val missing = tx
                    .select(MEDIA_LINK.ID)
                    .from(MEDIA_LINK)
                    .where(MEDIA_LINK.ID.`in`(chunk), MEDIA_LINK.MISSING_SINCE.isNotNull)
                    .awaitInto<MediaLinkId>()
                tx.rememberDeleted(missing, Clock.System.now())
                tx
                    .deleteFrom(MEDIA_LINK)
                    .where(MEDIA_LINK.ID.`in`(missing), MEDIA_LINK.MISSING_SINCE.isNotNull)
                    .returningResult(MEDIA_LINK.ID)
                    .awaitInto<MediaLinkId>()
            }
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

private val REPLACING_STEPS = listOf(ImportStep.PLACED_TEMPORARY, ImportStep.OLD_IN_BIN, ImportStep.RENAMED)

/** Disks with FAT only store every other second. */
private const val TIME_PRECISION = 2_000L

/** The file wasn't missing in the last scan. */
fun isPresent(): Condition = MEDIA_LINK.MISSING_SINCE.isNull

private fun isAt(filePath: String?): Condition = filePath?.let { MEDIA_LINK.FILE_PATH.eq(it) } ?: DSL.noCondition()

/** The state in which a file is processed again when that failed before. */
private fun retriedState(): Field<String?> =
    DSL
        .`when`(
            MEDIA_LINK.LIFECYCLE_STATE
                .eq(LifecycleState.FAILED.name)
                .and(MEDIA_LINK.DESCRIPTOR.`in`(PLAYABLE_DESCRIPTORS)),
            LifecycleState.NEW.name,
        ).otherwise(MEDIA_LINK.LIFECYCLE_STATE)

private fun hasOpenJob(condition: Condition = DSL.noCondition()): Condition =
    DSL.exists(
        DSL
            .selectOne()
            .from(JOB)
            .where(
                condition,
                JOB.TARGET_KIND.eq("MEDIA_LINK"),
                JOB.TARGET_ID.eq(MEDIA_LINK.ID.cast(String::class.java)),
                JOB.STATE.`in`("PENDING", "RUNNING"),
            ),
    )

/**
 * How the message of a [ProblemCode.NEEDS_EPISODE] ends. Nothing else tells which show a file without a title belongs to.
 *
 * @param showId the remote id of the show.
 */
fun missingEpisodeSuffix(showId: String): String = " not present in $showId metadata"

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
            .and(MEDIA_LINK.ROOT_METADATA_ID.isNull)
            .andNot(isWaitingForDetails()),
    )

/** Stopped by anything other than a missing match. */
fun isBroken(): Condition =
    hasProblem(ProblemCode.entries.filter { it.needsAttention && it != ProblemCode.NO_MATCH })
        .or(MEDIA_LINK.LIFECYCLE_STATE.eq(LifecycleState.FAILED.name).andNot(isWaitingForDetails()))
        .and(isUnmatched().not())

/** Can't be played yet because the provider is still loading its title, but nobody has to do anything. */
fun isWaitingForDetails(): Condition =
    MEDIA_LINK.LIFECYCLE_STATE
        .ne(LifecycleState.READY.name)
        .and(hasProblem(listOf(ProblemCode.WAITING_FOR_DETAILS)))
        .andNot(hasProblem(ProblemCode.entries.filter { it.needsAttention }))

/** Others failed or are still being processed. */
internal val MediaLink.isReady: Boolean
    get() = lifecycleState == null || lifecycleState == LifecycleState.READY.name
