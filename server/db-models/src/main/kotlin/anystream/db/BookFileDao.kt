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
import anystream.db.tables.references.BOOK_LINK
import anystream.db.tables.references.BOOK_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.READING_STATE
import anystream.db.util.awaitInto
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MediaType
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.BookFormat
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
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL
import org.jooq.impl.DSL.exists
import org.jooq.impl.DSL.notExists
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock

private val infoJson = Json { ignoreUnknownKeys = true }

/** What is known about a file, from its metadata or else from its name and folders. */
@Serializable
data class BookInfo(
    val format: BookFormat,
    val title: String,
    val author: String? = null,
    val series: String? = null,
    /** In the [series], as it is written like `1.5`. */
    val number: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val description: String = "",
    /** Pages, or the chapters of an EPUB. 0 when it isn't known. */
    val length: Int = 0,
    val isRightToLeft: Boolean = false,
    val isbn: String? = null,
)

internal fun decodeBookInfo(json: String): BookInfo = infoJson.decodeFromString(json)

/** Which files belong to which books. Has to be guarded by the caller. */
@SingleIn(ServerScope::class)
@Inject
class BookFileDao(
    private val db: DSLContext,
) {
    suspend fun save(
        id: MediaLinkId,
        info: BookInfo,
    ) {
        val json = infoJson.encodeToString(info)
        db
            .insertInto(BOOK_LINK)
            .set(BOOK_LINK.MEDIA_LINK_ID, id)
            .set(BOOK_LINK.INFO, json)
            .onConflict(BOOK_LINK.MEDIA_LINK_ID)
            .doUpdate()
            .set(BOOK_LINK.INFO, json)
            .awaitFirstOrNull()
    }

    /** The files of a book and what they say about it, the best one to read first. */
    suspend fun findFiles(bookId: MetadataId): List<Pair<MediaLinkId, BookInfo>> =
        db
            .select(BOOK_LINK.MEDIA_LINK_ID, BOOK_LINK.INFO)
            .from(BOOK_LINK)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(BOOK_LINK.MEDIA_LINK_ID))
            .where(MEDIA_LINK.METADATA_ID.eq(bookId), isPresent())
            .orderBy(MEDIA_LINK.FILE_PATH)
            .fetchAsync()
            .await()
            .map { (id, json) -> id!! to decodeBookInfo(json!!) }
            .sortedBy { (_, info) -> info.format }

    suspend fun findByKey(key: String): MetadataId? =
        db
            .select(BOOK_TITLE.METADATA_ID)
            .from(BOOK_TITLE)
            .where(BOOK_TITLE.KEY.eq(key))
            .awaitInto<MetadataId>()
            .singleOrNull()

    /** The book of the first of the files at [paths] that has one. */
    suspend fun findByPaths(
        paths: List<String>,
        libraryId: LibraryId,
    ): MetadataId? =
        db
            .select(MEDIA_LINK.METADATA_ID)
            .from(MEDIA_LINK)
            .join(BOOK_TITLE)
            .on(BOOK_TITLE.METADATA_ID.eq(MEDIA_LINK.METADATA_ID))
            .where(MEDIA_LINK.FILE_PATH.`in`(paths), isPresent(), BOOK_TITLE.KEY.startsWith("$libraryId/"))
            .orderBy(MEDIA_LINK.FILE_PATH)
            .limit(1)
            .awaitInto<MetadataId>()
            .singleOrNull()

    suspend fun countFiles(bookId: MetadataId): Int = db.fetchCountAsync(MEDIA_LINK, MEDIA_LINK.METADATA_ID.eq(bookId))

    suspend fun create(
        key: String,
        info: BookInfo,
    ): MetadataId {
        val now = Clock.System.now()
        val metadata = Metadata(
            id = MetadataId(ObjectId.next()),
            title = info.title,
            createdAt = now,
            updatedAt = now,
            mediaKind = MediaKind.BOOK,
            mediaType = MediaType.BOOK,
        ).with(info)
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx.insertInto(METADATA).set(MetadataRecord(metadata)).awaitFirstOrNull()
            tx
                .insertInto(BOOK_TITLE)
                .set(BOOK_TITLE.METADATA_ID, metadata.id)
                .set(BOOK_TITLE.KEY, key)
                .set(BOOK_TITLE.SERIES, info.series)
                .set(BOOK_TITLE.SERIES_NUMBER, info.number)
                .awaitFirstOrNull()
        }
        return metadata.id
    }

    /** Describes a book by the [info] of its best file. The [key] stays as it is when another book has the new one. */
    suspend fun update(
        bookId: MetadataId,
        key: String,
        info: BookInfo,
    ) {
        val existing = db
            .selectFrom(METADATA)
            .where(METADATA.ID.eq(bookId))
            .awaitInto<Metadata>()
            .singleOrNull() ?: return
        val new = existing.with(info)
        if (new != existing) {
            db
                .update(METADATA)
                .set(METADATA.TITLE, new.title)
                .set(METADATA.SORT_TITLE, new.sortTitle)
                .set(METADATA.ORIGINAL_TITLE, new.originalTitle)
                .set(METADATA.INDEX, new.index)
                .set(METADATA.OVERVIEW, new.overview)
                .set(METADATA.FIRST_AVAILABLE_AT, new.firstAvailableAt)
                .set(METADATA.UPDATED_AT, Clock.System.now())
                .set(METADATA.NEXT_REFRESH_AT, nextLookup(new.title.orEmpty(), new.originalTitle))
                .where(METADATA.ID.eq(bookId))
                .awaitFirstOrNull()
        }
        db
            .update(BOOK_TITLE)
            .set(BOOK_TITLE.SERIES, info.series)
            .set(BOOK_TITLE.SERIES_NUMBER, info.number)
            .where(BOOK_TITLE.METADATA_ID.eq(bookId))
            .awaitFirstOrNull()
        if (findByKey(key) == null) {
            db
                .update(BOOK_TITLE)
                .set(BOOK_TITLE.KEY, key)
                .where(BOOK_TITLE.METADATA_ID.eq(bookId))
                .awaitFirstOrNull()
        }
        db.fillBookDetails(bookId)
    }

    private fun Metadata.with(info: BookInfo): Metadata =
        copy(
            title = info.title,
            sortTitle = info.sortTitle,
            originalTitle = info.author,
            index = info.number?.substringBefore('.')?.toIntOrNull(),
            overview = info.description,
            firstAvailableAt = info.year?.let { LocalDate(it, 1, 1).atStartOfDayIn(TimeZone.UTC) },
        )

    /** Removes a book that no file is left of. Users go on in its [replacement], unless they have read that one later. */
    suspend fun removeUnused(
        bookId: MetadataId,
        replacement: MetadataId? = null,
    ) {
        if (countFiles(bookId) > 0) return
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            replacement?.let { tx.moveReadingStates(bookId, it) }
            tx.deleteFrom(METADATA).where(METADATA.ID.eq(bookId), METADATA.MEDIA_TYPE.eq(MediaType.BOOK)).awaitFirstOrNull()
        }
    }

    private suspend fun DSLContext.moveReadingStates(
        from: MetadataId,
        to: MetadataId,
    ) {
        val other = READING_STATE.`as`("other_state")

        fun ofSameUser(condition: Condition) =
            DSL
                .selectOne()
                .from(other)
                .where(other.USER_ID.eq(READING_STATE.USER_ID), condition)
        deleteFrom(READING_STATE)
            .where(
                READING_STATE.METADATA_ID.eq(to),
                exists(ofSameUser(other.METADATA_ID.eq(from).and(other.UPDATED_AT.gt(READING_STATE.UPDATED_AT)))),
            ).awaitFirstOrNull()
        update(READING_STATE)
            .set(READING_STATE.METADATA_ID, to)
            .where(READING_STATE.METADATA_ID.eq(from), notExists(ofSameUser(other.METADATA_ID.eq(to))))
            .awaitFirstOrNull()
    }

    /** The version of the file that the cover was read from. */
    suspend fun findCover(bookId: MetadataId): String? =
        db
            .select(BOOK_TITLE.COVER)
            .from(BOOK_TITLE)
            .where(BOOK_TITLE.METADATA_ID.eq(bookId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /** Has to be done after the cover was saved, it is read again otherwise. */
    suspend fun setCover(
        bookId: MetadataId,
        version: String,
    ) {
        db
            .update(BOOK_TITLE)
            .set(BOOK_TITLE.COVER, version)
            .where(BOOK_TITLE.METADATA_ID.eq(bookId))
            .awaitFirstOrNull()
    }
}

/** The issues of a comic are usually called like their series, 10 has to come after 9. */
private val BookInfo.sortTitle: String?
    get() {
        val issue = number?.takeIf { format == BookFormat.COMIC } ?: return null
        val whole = issue.substringBefore('.')
        return series?.let { "$it ${whole.padStart(5, '0')}${issue.drop(whole.length)}" }
    }
