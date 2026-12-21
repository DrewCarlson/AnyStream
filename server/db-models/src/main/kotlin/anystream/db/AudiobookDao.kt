/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import anystream.db.tables.references.AUDIOBOOK_FILE
import anystream.db.tables.references.AUDIOBOOK_STATE
import anystream.db.tables.references.AUDIOBOOK_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.noCondition
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val USUAL_SPEED = 100

/** Less than this is left of a finished book, as most end with the names of those who made it. */
private val MAX_REMAINING = 1.minutes
private const val MAX_REMAINING_SHARE = 0.05

/** The audiobooks with a file to play that a user can see, and where each user is in them. */
@SingleIn(ServerScope::class)
@Inject
class AudiobookDao(
    private val db: DSLContext,
    private val tagsDao: TagsDao,
    private val mediaLinkDao: MediaLinkDao,
) {
    private class State(
        val fileId: MediaLinkId?,
        val position: Duration,
        val speed: Int,
        val updatedAt: Instant,
    )

    /** All books of a library from A to Z. */
    suspend fun findAll(
        libraryId: LibraryId,
        access: ContentAccess,
        userId: UserId,
    ): List<Audiobook> = find(access, userId, libraryId = libraryId).sortedWith(compareBy({ it.title.toSortText() }, { it.id.value }))

    /** In the order of [ids], those that can't be played are left out. */
    suspend fun findByIds(
        ids: List<MetadataId>,
        access: ContentAccess,
        userId: UserId?,
    ): List<Audiobook> {
        if (ids.isEmpty()) return emptyList()
        val books = find(access, userId, METADATA.ID.`in`(ids)).associateBy(Audiobook::id)
        return ids.mapNotNull(books::get)
    }

    /** What the user has started but not finished, last played first. */
    suspend fun findInProgress(
        userId: UserId,
        access: ContentAccess,
        limit: Int,
    ): List<Audiobook> {
        val started = db
            .select(AUDIOBOOK_STATE.METADATA_ID)
            .from(AUDIOBOOK_STATE)
            .where(AUDIOBOOK_STATE.USER_ID.eq(userId), AUDIOBOOK_STATE.MEDIA_LINK_ID.isNotNull)
            .awaitInto<MetadataId>()
        return findByIds(started, access, userId)
            .filter { it.progress?.isFinished == false }
            .sortedByDescending { it.progress?.updatedAt }
            .take(limit)
    }

    /** Null when the user can't see it. */
    suspend fun find(
        bookId: MetadataId,
        access: ContentAccess,
        userId: UserId,
    ): AudiobookResponse? {
        val book = findByIds(listOf(bookId), access, userId).firstOrNull() ?: return null
        val parts = findParts(listOf(bookId))[bookId].orEmpty()
        val overview = db
            .select(METADATA.OVERVIEW)
            .from(METADATA)
            .where(METADATA.ID.eq(bookId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()
        return AudiobookResponse(
            // Without files that are missing.
            book = book.copy(duration = parts.lastOrNull()?.run { start + duration } ?: ZERO),
            parts = parts,
            chapters = findChapters(bookId, parts),
            overview = overview,
            genres = tagsDao.findGenresForMetadata(bookId).map { it.name }.sortedBy(String::lowercase),
            speed = (findStates(userId, listOf(bookId))[bookId]?.speed ?: USUAL_SPEED) / 100f,
            libraryId = mediaLinkDao.findLibraryId(bookId, access),
            aboutAuthors = db.findBookAuthors(bookId),
            detailsUrl = db.findBookDetailsUrl(bookId),
        )
    }

    private suspend fun find(
        access: ContentAccess,
        userId: UserId?,
        condition: Condition = noCondition(),
        libraryId: LibraryId? = null,
    ): List<Audiobook> {
        val hasCover = hasPoster()
        val books = db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                AUDIOBOOK_TITLE.AUTHORS,
                AUDIOBOOK_TITLE.NARRATORS,
                AUDIOBOOK_TITLE.SERIES,
                AUDIOBOOK_TITLE.SERIES_PART,
                METADATA.FIRST_AVAILABLE_AT,
                METADATA.RUNTIME,
                METADATA.CREATED_AT,
                hasCover,
            ).from(METADATA)
            .join(AUDIOBOOK_TITLE)
            .on(AUDIOBOOK_TITLE.METADATA_ID.eq(METADATA.ID))
            .where(METADATA.MEDIA_TYPE.eq(MediaType.AUDIOBOOK), condition, METADATA.ID.`in`(playableTitleIds(access, libraryId)))
            .fetchAsync()
            .await()
        val ids = books.map { it.value1()!! }
        val states = if (userId == null) emptyMap() else findStates(userId, ids).filterValues { it.fileId != null }
        val parts = findParts(states.keys)
        return books.map { (id, title, authors, narrators, series, seriesPart, releasedAt, runtime, addedAt, isCovered) ->
            Audiobook(
                id = id!!,
                title = title.orEmpty(),
                authors = authors.toNames(),
                narrators = narrators.toNames(),
                series = series,
                seriesPart = seriesPart,
                year = releasedAt?.toLocalDateTime(TimeZone.UTC)?.year,
                duration = runtime ?: ZERO,
                coverId = id.takeIf { isCovered },
                addedAt = addedAt!!,
                progress = states[id]?.toProgress(parts[id].orEmpty()),
            )
        }
    }

    private fun String?.toNames(): List<String> = audiobookJson.decodeFromString(this ?: "[]")

    /** Null when the file is missing. */
    private fun State.toProgress(parts: List<AudiobookPart>): AudiobookProgress? {
        val part = parts.find { it.mediaLinkId == fileId } ?: return null
        val end = parts.last().run { start + duration }
        val current = part.start + position.coerceIn(ZERO, part.duration)
        val isFinished = end.isPositive() && end - current <= minOf(MAX_REMAINING, end * MAX_REMAINING_SHARE)
        return AudiobookProgress(current, updatedAt, isFinished)
    }

    private suspend fun findParts(bookIds: Collection<MetadataId>): Map<MetadataId, List<AudiobookPart>> =
        db
            .select(MEDIA_LINK.METADATA_ID, MEDIA_LINK.ID, AUDIOBOOK_FILE.DURATION_MS)
            .from(AUDIOBOOK_FILE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(AUDIOBOOK_FILE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.METADATA_ID.`in`(bookIds), isPresent())
            .orderBy(AUDIOBOOK_FILE.PLACE, MEDIA_LINK.FILE_PATH)
            .fetchAsync()
            .await()
            .groupBy { it.value1()!! }
            .mapValues { (_, files) ->
                var start = ZERO
                files.map { (_, id, duration) ->
                    AudiobookPart(id!!, start, (duration ?: 0).milliseconds).also { start += it.duration }
                }
            }

    /** The ones inside of the files, or else the files themselves. */
    private suspend fun findChapters(
        bookId: MetadataId,
        parts: List<AudiobookPart>,
    ): List<AudiobookChapter> {
        val tags = db
            .select(MEDIA_LINK.ID, AUDIOBOOK_FILE.TAGS)
            .from(AUDIOBOOK_FILE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(AUDIOBOOK_FILE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.METADATA_ID.eq(bookId))
            .fetchAsync()
            .await()
            .associate { (id, json) -> id!! to audiobookJson.decodeFromString<AudiobookTags>(json!!) }
        // Some programs give the name of the book to all of them.
        val shared = tags.values
            .mapNotNull(AudiobookTags::chapter)
            .groupingBy { it }
            .eachCount()
            .filterValues { it > 1 }
            .keys
        val marks = parts.flatMap { part ->
            val file = tags[part.mediaLinkId]
            val inside = file?.chapters.orEmpty()
            if (inside.size > 1) {
                inside.map { part.start + it.start to it.title }
            } else {
                listOf(part.start to (file?.chapter?.takeIf { it !in shared } ?: inside.firstOrNull()?.title))
            }
        }
        if (marks.size < 2) return emptyList()
        val end = parts.last().run { start + duration }
        return marks.mapIndexed { index, (start, title) ->
            AudiobookChapter(title, start, (marks.getOrNull(index + 1)?.first ?: end) - start)
        }
    }

    private suspend fun findStates(
        userId: UserId,
        bookIds: List<MetadataId>,
    ): Map<MetadataId, State> =
        db
            .select(
                AUDIOBOOK_STATE.METADATA_ID,
                AUDIOBOOK_STATE.MEDIA_LINK_ID,
                AUDIOBOOK_STATE.POSITION,
                AUDIOBOOK_STATE.SPEED,
                AUDIOBOOK_STATE.UPDATED_AT,
            ).from(AUDIOBOOK_STATE)
            .where(
                AUDIOBOOK_STATE.USER_ID.eq(userId),
                // Those of a whole library can be more than a query can have values.
                if (bookIds.size == 1) AUDIOBOOK_STATE.METADATA_ID.eq(bookIds.single()) else noCondition(),
            ).fetchAsync()
            .await()
            .associate { (bookId, fileId, position, speed, updatedAt) ->
                bookId!! to State(fileId, position ?: ZERO, speed ?: USUAL_SPEED, updatedAt!!)
            }.filterKeys(bookIds.toSet()::contains)

    /** Where the user is in the file, null unless it is the one of its book that they have played last. */
    suspend fun findPosition(
        userId: UserId,
        fileId: MediaLinkId,
    ): Duration? =
        db
            .select(AUDIOBOOK_STATE.POSITION)
            .from(AUDIOBOOK_STATE)
            .where(AUDIOBOOK_STATE.USER_ID.eq(userId), AUDIOBOOK_STATE.MEDIA_LINK_ID.eq(fileId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /**
     * Remember where the user is in the book with the file [fileId].
     *
     * @param startsBook whether this can be the first position in the book.
     * @return false when nothing was stored.
     */
    suspend fun savePosition(
        userId: UserId,
        fileId: MediaLinkId,
        position: Duration,
        startsBook: Boolean,
    ): Boolean {
        val bookId = mediaLinkDao.findById(fileId)?.metadataId ?: return false
        val isUpdated = db
            .update(AUDIOBOOK_STATE)
            .set(AUDIOBOOK_STATE.MEDIA_LINK_ID, fileId)
            .set(AUDIOBOOK_STATE.POSITION, position)
            .set(AUDIOBOOK_STATE.UPDATED_AT, Clock.System.now())
            .where(
                AUDIOBOOK_STATE.USER_ID.eq(userId),
                AUDIOBOOK_STATE.METADATA_ID.eq(bookId),
                // There is only a speed before.
                if (startsBook) noCondition() else AUDIOBOOK_STATE.MEDIA_LINK_ID.isNotNull,
            ).awaitFirstOrNull() == 1
        if (isUpdated || !startsBook) return isUpdated
        insert(userId, bookId, fileId, position, USUAL_SPEED)
        return true
    }

    /**
     * Remember where the user was in the book without a connection, unless something was changed about it later.
     *
     * @param startsBook see [savePosition].
     */
    suspend fun saveOfflinePosition(
        userId: UserId,
        fileId: MediaLinkId,
        position: Duration,
        startsBook: Boolean,
        playedAt: Instant,
    ) {
        val bookId = mediaLinkDao.findById(fileId)?.metadataId ?: return
        val stored = findStates(userId, listOf(bookId))[bookId]
        if (stored?.fileId == null && !startsBook) return
        if (stored == null) return insert(userId, bookId, fileId, position, USUAL_SPEED, playedAt)
        if (stored.updatedAt >= playedAt) return
        db
            .update(AUDIOBOOK_STATE)
            .set(AUDIOBOOK_STATE.MEDIA_LINK_ID, fileId)
            .set(AUDIOBOOK_STATE.POSITION, position)
            .set(AUDIOBOOK_STATE.UPDATED_AT, playedAt)
            .where(AUDIOBOOK_STATE.USER_ID.eq(userId), AUDIOBOOK_STATE.METADATA_ID.eq(bookId))
            .awaitFirstOrNull()
    }

    suspend fun saveSpeed(
        userId: UserId,
        bookId: MetadataId,
        speed: Float,
    ) {
        val percent = (speed * 100).roundToInt()
        val isUpdated = db
            .update(AUDIOBOOK_STATE)
            .set(AUDIOBOOK_STATE.SPEED, percent)
            .where(AUDIOBOOK_STATE.USER_ID.eq(userId), AUDIOBOOK_STATE.METADATA_ID.eq(bookId))
            .awaitFirstOrNull() == 1
        if (!isUpdated) insert(userId, bookId, null, ZERO, percent)
    }

    /** Put the user at the end of the book, or before its start. Their speed stays. */
    suspend fun setFinished(
        userId: UserId,
        bookId: MetadataId,
        isFinished: Boolean,
    ) {
        val last = if (isFinished) findParts(listOf(bookId))[bookId]?.lastOrNull() ?: return else null
        val isUpdated = db
            .update(AUDIOBOOK_STATE)
            .set(AUDIOBOOK_STATE.MEDIA_LINK_ID, last?.mediaLinkId)
            .set(AUDIOBOOK_STATE.POSITION, last?.duration ?: ZERO)
            .set(AUDIOBOOK_STATE.UPDATED_AT, Clock.System.now())
            .where(AUDIOBOOK_STATE.USER_ID.eq(userId), AUDIOBOOK_STATE.METADATA_ID.eq(bookId))
            .awaitFirstOrNull() == 1
        if (!isUpdated && last != null) insert(userId, bookId, last.mediaLinkId, last.duration, USUAL_SPEED)
    }

    private suspend fun insert(
        userId: UserId,
        bookId: MetadataId,
        fileId: MediaLinkId?,
        position: Duration,
        speed: Int,
        updatedAt: Instant = Clock.System.now(),
    ) {
        db
            .insertInto(AUDIOBOOK_STATE)
            .set(AUDIOBOOK_STATE.USER_ID, userId)
            .set(AUDIOBOOK_STATE.METADATA_ID, bookId)
            .set(AUDIOBOOK_STATE.MEDIA_LINK_ID, fileId)
            .set(AUDIOBOOK_STATE.POSITION, position)
            .set(AUDIOBOOK_STATE.SPEED, speed)
            .set(AUDIOBOOK_STATE.UPDATED_AT, updatedAt)
            .onConflictDoNothing()
            .awaitFirstOrNull()
    }
}
