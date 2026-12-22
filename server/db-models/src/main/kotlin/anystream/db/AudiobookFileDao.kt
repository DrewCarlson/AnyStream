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

import anystream.db.tables.records.MetadataRecord
import anystream.db.tables.references.AUDIOBOOK_FILE
import anystream.db.tables.references.AUDIOBOOK_STATE
import anystream.db.tables.references.AUDIOBOOK_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.db.util.isWithinPath
import anystream.di.ServerScope
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.util.ObjectId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.notExists
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Duration

internal val audiobookJson = Json { ignoreUnknownKeys = true }

/** Where a chapter starts in its file. */
@Serializable
data class AudiobookMark(
    val start: Duration,
    val title: String? = null,
)

/** What is known about a file of an audiobook, from its tags or else from the names of its folders. */
@Serializable
data class AudiobookTags(
    /** Of the book. */
    val title: String,
    val authors: List<String> = emptyList(),
    val narrators: List<String> = emptyList(),
    val series: String? = null,
    val seriesPart: String? = null,
    val year: Int? = null,
    val description: String? = null,
    val genres: List<String> = emptyList(),
    /** Of the whole file. */
    val chapter: String? = null,
    val disc: Int? = null,
    val number: Int? = null,
    val duration: Duration = Duration.ZERO,
    /** Chapters inside of the file. */
    val chapters: List<AudiobookMark> = emptyList(),
    val hasPicture: Boolean = false,
    val isbn: String? = null,
)

data class AudiobookFile(
    val id: MediaLinkId,
    val path: String,
    val tags: AudiobookTags,
)

/** Which files belong to which audiobooks. Has to be guarded by the caller. */
@SingleIn(ServerScope::class)
@Inject
class AudiobookFileDao(
    private val db: DSLContext,
    private val musicFileDao: MusicFileDao,
) {
    /** Without those that are missing, in no order. */
    suspend fun findByBook(bookId: MetadataId): List<AudiobookFile> =
        db
            .select(MEDIA_LINK.ID, MEDIA_LINK.FILE_PATH, AUDIOBOOK_FILE.TAGS)
            .from(AUDIOBOOK_FILE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(AUDIOBOOK_FILE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.METADATA_ID.eq(bookId), MEDIA_LINK.FILE_PATH.isNotNull, isPresent())
            .fetchAsync()
            .await()
            .map { (id, path, tags) -> AudiobookFile(id!!, path!!, audiobookJson.decodeFromString(tags!!)) }

    /** The books with files at or below [path]. */
    suspend fun findBooks(path: String): List<MetadataId> =
        db
            .selectDistinct(MEDIA_LINK.METADATA_ID)
            .from(AUDIOBOOK_FILE)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(AUDIOBOOK_FILE.MEDIA_LINK_ID))
            .where(MEDIA_LINK.FILE_PATH.isWithinPath(path), MEDIA_LINK.METADATA_ID.isNotNull, isPresent())
            .awaitInto()

    /** Whether files at or below [folder] belong to another book than [bookId]. */
    suspend fun hasOtherBook(
        folder: String,
        bookId: MetadataId,
    ): Boolean =
        db.fetchCountAsync(
            MEDIA_LINK,
            MEDIA_LINK.MEDIA_KIND
                .eq(MediaKind.AUDIOBOOK)
                .and(MEDIA_LINK.FILE_PATH.isWithinPath(folder))
                .and(MEDIA_LINK.METADATA_ID.ne(bookId)),
        ) > 0

    /** The book with this [key], which is created with the [title] when there is none. */
    suspend fun findOrCreate(
        key: String,
        title: String,
    ): MetadataId {
        val existing = db
            .select(AUDIOBOOK_TITLE.METADATA_ID)
            .from(AUDIOBOOK_TITLE)
            .where(AUDIOBOOK_TITLE.KEY.eq(key))
            .awaitInto<MetadataId>()
            .singleOrNull()
        if (existing != null) return existing
        val now = Clock.System.now()
        val book = Metadata(
            id = MetadataId(ObjectId.next()),
            title = title,
            createdAt = now,
            updatedAt = now,
            mediaKind = MediaKind.AUDIOBOOK,
            mediaType = MediaType.AUDIOBOOK,
        )
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.insertInto(METADATA).set(MetadataRecord(book)).awaitFirstOrNull()
            tx
                .insertInto(AUDIOBOOK_TITLE)
                .set(AUDIOBOOK_TITLE.METADATA_ID, book.id)
                .set(AUDIOBOOK_TITLE.KEY, key)
                .set(AUDIOBOOK_TITLE.AUTHORS, "[]")
                .set(AUDIOBOOK_TITLE.NARRATORS, "[]")
                .awaitFirstOrNull()
        }
        return book.id
    }

    suspend fun save(file: AudiobookFile) {
        val tags = audiobookJson.encodeToString(file.tags)
        val duration = file.tags.duration.inWholeMilliseconds
        db
            .insertInto(AUDIOBOOK_FILE)
            .set(AUDIOBOOK_FILE.MEDIA_LINK_ID, file.id)
            .set(AUDIOBOOK_FILE.PLACE, 0)
            .set(AUDIOBOOK_FILE.DURATION_MS, duration)
            .set(AUDIOBOOK_FILE.TAGS, tags)
            .onConflict(AUDIOBOOK_FILE.MEDIA_LINK_ID)
            .doUpdate()
            .set(AUDIOBOOK_FILE.DURATION_MS, duration)
            .set(AUDIOBOOK_FILE.TAGS, tags)
            .awaitFirstOrNull()
    }

    /** Store the order of the [files] and what they tell about the book. */
    suspend fun update(
        bookId: MetadataId,
        files: List<AudiobookFile>,
    ) {
        val tags = files.map(AudiobookFile::tags)
        val authors = tags.map(AudiobookTags::authors).firstOrNull(List<String>::isNotEmpty).orEmpty()
        val narrators = tags.map(AudiobookTags::narrators).firstOrNull(List<String>::isNotEmpty).orEmpty()
        val withSeries = tags.firstOrNull { it.series != null }
        val runtime = tags.fold(Duration.ZERO) { sum, file -> sum + file.duration }
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            files.forEachIndexed { index, file ->
                tx
                    .update(AUDIOBOOK_FILE)
                    .set(AUDIOBOOK_FILE.PLACE, index)
                    .where(AUDIOBOOK_FILE.MEDIA_LINK_ID.eq(file.id), AUDIOBOOK_FILE.PLACE.ne(index))
                    .awaitFirstOrNull()
            }
            tx
                .update(METADATA)
                .set(METADATA.TITLE, tags.first().title)
                .set(METADATA.ORIGINAL_TITLE, authors.joinToString())
                .set(METADATA.OVERVIEW, tags.firstNotNullOfOrNull(AudiobookTags::description))
                .set(
                    METADATA.FIRST_AVAILABLE_AT,
                    tags.firstNotNullOfOrNull(AudiobookTags::year)?.let { LocalDate(it, 1, 1).atStartOfDayIn(TimeZone.UTC) },
                ).set(METADATA.RUNTIME, runtime)
                .set(METADATA.UPDATED_AT, Clock.System.now())
                .set(METADATA.NEXT_REFRESH_AT, nextLookup(tags.first().title, authors.joinToString()))
                .where(METADATA.ID.eq(bookId))
                .awaitFirstOrNull()
            tx
                .update(AUDIOBOOK_TITLE)
                .set(AUDIOBOOK_TITLE.AUTHORS, audiobookJson.encodeToString(authors))
                .set(AUDIOBOOK_TITLE.NARRATORS, audiobookJson.encodeToString(narrators))
                .set(AUDIOBOOK_TITLE.SERIES, withSeries?.series)
                .set(AUDIOBOOK_TITLE.SERIES_PART, withSeries?.seriesPart)
                .where(AUDIOBOOK_TITLE.METADATA_ID.eq(bookId))
                .awaitFirstOrNull()
        }
        musicFileDao.setGenres(bookId, tags.map(AudiobookTags::genres).firstOrNull(List<String>::isNotEmpty).orEmpty())
        db.fillBookDetails(bookId)
    }

    /** Let users go on where they were in the file [id] after it became a part of [bookId], unless they are somewhere else in it. */
    suspend fun moveStates(
        id: MediaLinkId,
        bookId: MetadataId,
    ) = db.transactionCoroutine { it.dsl().moveAudiobookStates(id, bookId) }

    /** Removes a book that no file is left of, false when it has some. */
    suspend fun removeUnused(bookId: MetadataId): Boolean {
        if (db.fetchCountAsync(MEDIA_LINK, MEDIA_LINK.METADATA_ID.eq(bookId)) > 0) return false
        db
            .deleteFrom(METADATA)
            .where(METADATA.ID.eq(bookId), METADATA.MEDIA_KIND.eq(MediaKind.AUDIOBOOK))
            .awaitFirstOrNull()
        return true
    }

    /** The version of the file that the cover was read from. */
    suspend fun findCover(bookId: MetadataId): String? =
        db
            .select(AUDIOBOOK_TITLE.COVER)
            .from(AUDIOBOOK_TITLE)
            .where(AUDIOBOOK_TITLE.METADATA_ID.eq(bookId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /** False when another one has replaced [old] meanwhile. */
    suspend fun replaceCover(
        bookId: MetadataId,
        old: String?,
        new: String?,
    ): Boolean =
        db
            .update(AUDIOBOOK_TITLE)
            .set(AUDIOBOOK_TITLE.COVER, new)
            .where(AUDIOBOOK_TITLE.METADATA_ID.eq(bookId), AUDIOBOOK_TITLE.COVER.isNotDistinctFrom(old))
            .awaitFirstOrNull() == 1
}

/** See [AudiobookFileDao.moveStates]. */
internal suspend fun DSLContext.moveAudiobookStates(
    id: MediaLinkId,
    bookId: MetadataId,
) {
    val isInOtherBook = AUDIOBOOK_STATE.MEDIA_LINK_ID.eq(id).and(AUDIOBOOK_STATE.METADATA_ID.ne(bookId))
    val other = AUDIOBOOK_STATE.`as`("other_state")
    // The later position counts. A book that isn't started only has a speed, which is no reason to lose one.
    deleteFrom(AUDIOBOOK_STATE)
        .where(
            AUDIOBOOK_STATE.METADATA_ID.eq(bookId),
            exists(
                DSL
                    .selectOne()
                    .from(other)
                    .where(
                        other.USER_ID.eq(AUDIOBOOK_STATE.USER_ID),
                        other.MEDIA_LINK_ID.eq(id),
                        AUDIOBOOK_STATE.MEDIA_LINK_ID.isNull.or(other.UPDATED_AT.gt(AUDIOBOOK_STATE.UPDATED_AT)),
                    ),
            ),
        ).awaitFirstOrNull()
    update(AUDIOBOOK_STATE)
        .set(AUDIOBOOK_STATE.METADATA_ID, bookId)
        .where(
            isInOtherBook,
            notExists(
                DSL
                    .selectOne()
                    .from(other)
                    .where(other.USER_ID.eq(AUDIOBOOK_STATE.USER_ID), other.METADATA_ID.eq(bookId)),
            ),
        ).awaitFirstOrNull()
    // The file has only one position for each user.
    deleteFrom(AUDIOBOOK_STATE).where(isInOtherBook).awaitFirstOrNull()
}
