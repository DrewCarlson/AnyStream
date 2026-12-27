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

import anystream.db.tables.references.DIRECTORY
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.PLAYBACK_HISTORY
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.Descriptor
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLink
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL.coalesce
import org.jooq.impl.DSL.count
import org.jooq.impl.DSL.max
import org.jooq.impl.DSL.min
import org.jooq.impl.DSL.sum
import kotlin.time.Instant

/** What the files directly in a folder take. */
data class FolderSize(
    val libraryId: LibraryId,
    val path: String,
    val sizeBytes: Long,
    val files: Int,
)

/** What the videos of a movie or show take. */
data class TitleSize(
    val id: MetadataId,
    val sizeBytes: Long,
    val files: Int,
    /** When the newest video was added. */
    val addedAt: Instant,
    /** By anybody, null if never. */
    val lastWatchedAt: Instant?,
    /** When the first video was added. */
    val firstAddedAt: Instant,
)

/** How many are looked up with one query. */
private const val MAX_IDS = 500

/** Movie or episode, and its show. */
private val TITLE_ID: Field<MetadataId?> = coalesce(MEDIA_LINK.ROOT_METADATA_ID, MEDIA_LINK.METADATA_ID)

/** How much space the files take that aren't missing. Their sizes are those of the last scan. */
@SingleIn(ServerScope::class)
@Inject
class StorageDao(
    private val db: DSLContext,
) {
    suspend fun findFolderSizes(access: ContentAccess): List<FolderSize> =
        db
            .select(DIRECTORY.LIBRARY_ID, DIRECTORY.FILE_PATH, sum(MEDIA_LINK.SIZE_BYTES), count())
            .from(MEDIA_LINK)
            .join(DIRECTORY)
            .on(DIRECTORY.ID.eq(MEDIA_LINK.DIRECTORY_ID))
            .where(isPresent(), access.allowsFile())
            .groupBy(DIRECTORY.ID, DIRECTORY.LIBRARY_ID, DIRECTORY.FILE_PATH)
            .fetchAsync()
            .await()
            .map { (libraryId, path, size, files) -> FolderSize(libraryId!!, path!!, size?.toLong() ?: 0, files) }

    /**
     * The movies and shows with videos, the largest first.
     *
     * @param unusedSince only those that nobody watched and that got no video since then.
     */
    suspend fun findTitles(
        libraryId: LibraryId?,
        access: ContentAccess,
        unusedSince: Instant? = null,
    ): List<TitleSize> = findTitles(libraryId, access, findLastWatched()).filter { it.isUnusedSince(unusedSince) }

    /** The same without a look at the history, for those who know it. */
    internal suspend fun findTitlesWithoutHistory(libraryId: LibraryId?): List<TitleSize> =
        findTitles(libraryId, ContentAccess.All, db.findLastWatched(userId = null))

    private fun TitleSize.isUnusedSince(time: Instant?): Boolean = time == null || maxOf(addedAt, lastWatchedAt ?: addedAt) < time

    private suspend fun findTitles(
        libraryId: LibraryId?,
        access: ContentAccess,
        lastWatched: Map<MetadataId, Instant>,
    ): List<TitleSize> =
        db
            .select(TITLE_ID, sum(MEDIA_LINK.SIZE_BYTES), count(), max(MEDIA_LINK.CREATED_AT), min(MEDIA_LINK.CREATED_AT))
            .from(MEDIA_LINK)
            .where(isVideo(libraryId, access), TITLE_ID.isNotNull)
            .groupBy(TITLE_ID)
            .fetchAsync()
            .await()
            .map { (id, size, files, addedAt, firstAddedAt) ->
                TitleSize(id!!, size?.toLong() ?: 0, files, addedAt!!, lastWatched[id], firstAddedAt!!)
            }.sortedWith(compareByDescending(TitleSize::sizeBytes).thenBy { it.id.value })

    /** The history also knows what somebody started and then removed from what they are watching. */
    private suspend fun findLastWatched(): Map<MetadataId, Instant> {
        val titleId = coalesce(PLAYBACK_HISTORY.SHOW_ID, PLAYBACK_HISTORY.METADATA_ID)
        val history = db
            .select(titleId, max(PLAYBACK_HISTORY.STARTED_AT))
            .from(PLAYBACK_HISTORY)
            .groupBy(titleId)
            .fetchAsync()
            .await()
            .associate { (id, time) -> id!! to time!! }
        val watched = db.findLastWatched(userId = null)
        return (history.keys + watched.keys).associateWith { listOfNotNull(history[it], watched[it]).max() }
    }

    /** The movies and episodes with several videos, those that take the most space first. */
    suspend fun findTitlesWithVersions(
        libraryId: LibraryId?,
        access: ContentAccess,
    ): List<MetadataId> =
        db
            .select(MEDIA_LINK.METADATA_ID)
            .from(MEDIA_LINK)
            .where(isVideo(libraryId, access), MEDIA_LINK.METADATA_ID.isNotNull)
            .groupBy(MEDIA_LINK.METADATA_ID)
            .having(count().gt(1))
            .orderBy(sum(MEDIA_LINK.SIZE_BYTES).desc(), MEDIA_LINK.METADATA_ID)
            .awaitInto()

    /** The videos of movies and episodes, the largest first. */
    suspend fun findVersions(
        ids: List<MetadataId>,
        libraryId: LibraryId?,
        access: ContentAccess,
    ): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(isVideo(libraryId, access), MEDIA_LINK.METADATA_ID.`in`(ids))
            .orderBy(MEDIA_LINK.SIZE_BYTES.desc(), MEDIA_LINK.FILE_PATH)
            .awaitInto()

    /** All videos of [titleIds], with [libraryId] only those in this library. */
    suspend fun findVideosOfTitles(
        titleIds: List<MetadataId>,
        libraryId: LibraryId?,
        access: ContentAccess,
    ): List<MediaLink> =
        db
            .selectFrom(MEDIA_LINK)
            .where(isVideo(libraryId, access), TITLE_ID.`in`(titleIds))
            .orderBy(MEDIA_LINK.FILE_PATH)
            .awaitInto()

    suspend fun findVideos(
        ids: List<MediaLinkId>,
        access: ContentAccess,
    ): List<MediaLink> =
        ids.distinct().chunked(MAX_IDS).flatMap { chunk ->
            db
                .selectFrom(MEDIA_LINK)
                .where(isVideo(libraryId = null, access), MEDIA_LINK.ID.`in`(chunk))
                .awaitInto<MediaLink>()
        }

    private fun isVideo(
        libraryId: LibraryId?,
        access: ContentAccess,
    ): Condition =
        isPlayable(access, libraryId)
            .and(MEDIA_LINK.DESCRIPTOR.eq(Descriptor.VIDEO))
            .and(MEDIA_LINK.MEDIA_KIND.`in`(MediaKind.MOVIE, MediaKind.TV))
}
