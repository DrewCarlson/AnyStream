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

import anystream.db.tables.references.AUDIOBOOK_TITLE
import anystream.db.tables.references.BOOK_AUTHOR
import anystream.db.tables.references.BOOK_DETAILS
import anystream.db.tables.references.BOOK_DETAILS_AUTHOR
import anystream.db.tables.references.BOOK_TITLE
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.REQUESTED_LOOKUP
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.BookAuthor
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.serialization.json.Json
import org.jooq.DSLContext
import org.jooq.impl.DSL.coalesce
import org.jooq.kotlin.coroutines.transactionCoroutine
import kotlin.time.Clock
import kotlin.time.Instant

/** Whether the server may ask others about books. */
const val LOOK_UP_BOOKS_SETTING = "books.look_up_details"

/** Whether that includes Wire, and not only Open Library. */
const val ASK_WIRE_FOR_BOOKS_SETTING = "books.use_metadata_service"

/** What was found about a book. */
data class BookDetails(
    /** What was looked for. */
    val lookedUp: String,
    /** Null when nothing was found. */
    val workId: String? = null,
    val description: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    /** Whether a user says that it is this work. */
    val isChosen: Boolean = false,
    /** Only known of a chosen one. */
    val title: String? = null,
    val authors: List<String> = emptyList(),
)

data class StoredBookAuthor(
    val id: String,
    val name: String,
    val biography: String = "",
    val pictureId: Int? = null,
    val loadedAt: Instant = Clock.System.now(),
)

/** What the internet tells about books, apart from what is read from their files. */
@SingleIn(ServerScope::class)
@Inject
class BookDetailsDao(
    private val db: DSLContext,
) {
    suspend fun find(bookId: MetadataId): BookDetails? = db.findBookDetails(bookId)

    /** From its files, or as a user has entered it. */
    suspend fun findIsbn(bookId: MetadataId): String? =
        db
            .select(coalesce(BOOK_TITLE.ISBN, AUDIOBOOK_TITLE.ISBN))
            .from(METADATA)
            .leftJoin(BOOK_TITLE)
            .on(BOOK_TITLE.METADATA_ID.eq(METADATA.ID))
            .leftJoin(AUDIOBOOK_TITLE)
            .on(AUDIOBOOK_TITLE.METADATA_ID.eq(METADATA.ID))
            .where(METADATA.ID.eq(bookId))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /** @param authorIds of stored authors, in their order. */
    suspend fun save(
        bookId: MetadataId,
        details: BookDetails,
        authorIds: List<String>,
    ) {
        val values = mapOf(
            BOOK_DETAILS.LOOKED_UP to details.lookedUp,
            BOOK_DETAILS.WORK_ID to details.workId,
            BOOK_DETAILS.DESCRIPTION to details.description,
            BOOK_DETAILS.YEAR to details.year,
            BOOK_DETAILS.GENRES to Json.encodeToString(details.genres),
            BOOK_DETAILS.IS_CHOSEN to details.isChosen,
            BOOK_DETAILS.TITLE to details.title,
            BOOK_DETAILS.AUTHORS to Json.encodeToString(details.authors),
        )
        db.transactionCoroutine { configuration ->
            val tx = configuration.dsl()
            tx
                .insertInto(BOOK_DETAILS)
                .set(BOOK_DETAILS.METADATA_ID, bookId)
                .set(values)
                .onConflict(BOOK_DETAILS.METADATA_ID)
                .doUpdate()
                .set(values)
                .awaitFirstOrNull()
            tx.deleteFrom(BOOK_DETAILS_AUTHOR).where(BOOK_DETAILS_AUTHOR.METADATA_ID.eq(bookId)).awaitFirstOrNull()
            authorIds.forEachIndexed { index, authorId ->
                tx
                    .insertInto(BOOK_DETAILS_AUTHOR)
                    .set(BOOK_DETAILS_AUTHOR.METADATA_ID, bookId)
                    .set(BOOK_DETAILS_AUTHOR.AUTHOR_ID, authorId)
                    .set(BOOK_DETAILS_AUTHOR.PLACE, index)
                    .awaitFirstOrNull()
            }
        }
    }

    suspend fun findAuthor(id: String): StoredBookAuthor? =
        db
            .select(BOOK_AUTHOR.NAME, BOOK_AUTHOR.BIOGRAPHY, BOOK_AUTHOR.PICTURE_ID, BOOK_AUTHOR.LOADED_AT)
            .from(BOOK_AUTHOR)
            .where(BOOK_AUTHOR.ID.eq(id))
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.let { (name, biography, pictureId, loadedAt) ->
                StoredBookAuthor(id, name.orEmpty(), biography.orEmpty(), pictureId, loadedAt!!)
            }

    suspend fun saveAuthor(author: StoredBookAuthor) {
        val values = mapOf(
            BOOK_AUTHOR.NAME to author.name,
            BOOK_AUTHOR.BIOGRAPHY to author.biography,
            BOOK_AUTHOR.PICTURE_ID to author.pictureId,
            BOOK_AUTHOR.LOADED_AT to author.loadedAt,
        )
        db
            .insertInto(BOOK_AUTHOR)
            .set(BOOK_AUTHOR.ID, author.id)
            .set(values)
            .onConflict(BOOK_AUTHOR.ID)
            .doUpdate()
            .set(values)
            .awaitFirstOrNull()
    }

    /** Null unless the user can see one of the books of the author. */
    suspend fun findVisiblePicture(
        authorId: String,
        access: ContentAccess,
    ): Int? =
        db
            .select(BOOK_AUTHOR.PICTURE_ID)
            .from(BOOK_AUTHOR)
            .join(BOOK_DETAILS_AUTHOR)
            .on(BOOK_DETAILS_AUTHOR.AUTHOR_ID.eq(BOOK_AUTHOR.ID))
            .where(BOOK_AUTHOR.ID.eq(authorId), hasTitleFile(access, titleId = BOOK_DETAILS_AUTHOR.METADATA_ID))
            .limit(1)
            .fetchAsync()
            .await()
            .firstOrNull()
            ?.value1()

    /** The pictures of those of the authors who have a book, by the id of the author. */
    suspend fun findUsedPictures(authorIds: Collection<String>): Map<String, Int> =
        db
            .selectDistinct(BOOK_AUTHOR.ID, BOOK_AUTHOR.PICTURE_ID)
            .from(BOOK_AUTHOR)
            .join(BOOK_DETAILS_AUTHOR)
            .on(BOOK_DETAILS_AUTHOR.AUTHOR_ID.eq(BOOK_AUTHOR.ID))
            .where(BOOK_AUTHOR.ID.`in`(authorIds), BOOK_AUTHOR.PICTURE_ID.isNotNull)
            .fetchAsync()
            .await()
            .associate { it.value1()!! to it.value2()!! }

    /** @param isRequested whether a user still waits for an answer. */
    suspend fun setNextLookup(
        bookId: MetadataId,
        time: Instant,
        isRequested: Boolean = false,
    ) = db.setNextLookup(bookId, time, isRequested)

    suspend fun isLookupRequested(bookId: MetadataId): Boolean = db.isLookupRequested(bookId)
}

internal suspend fun DSLContext.isLookupRequested(id: MetadataId): Boolean =
    selectFrom(REQUESTED_LOOKUP)
        .where(REQUESTED_LOOKUP.METADATA_ID.eq(id))
        .fetchAsync()
        .await()
        .isNotEmpty

internal suspend fun DSLContext.setNextLookup(
    id: MetadataId,
    time: Instant,
    isRequested: Boolean,
) {
    if (isRequested) {
        insertInto(REQUESTED_LOOKUP)
            .set(REQUESTED_LOOKUP.METADATA_ID, id)
            .onConflictDoNothing()
            .awaitFirstOrNull()
    } else {
        deleteFrom(REQUESTED_LOOKUP).where(REQUESTED_LOOKUP.METADATA_ID.eq(id)).awaitFirstOrNull()
    }
    update(METADATA)
        .set(METADATA.NEXT_REFRESH_AT, time.toEpochMilliseconds())
        .where(METADATA.ID.eq(id))
        .awaitFirstOrNull()
}

internal suspend fun DSLContext.findBookDetails(bookId: MetadataId): BookDetails? =
    selectFrom(BOOK_DETAILS)
        .where(BOOK_DETAILS.METADATA_ID.eq(bookId))
        .fetchAsync()
        .await()
        .firstOrNull()
        ?.let { row ->
            BookDetails(
                lookedUp = row[BOOK_DETAILS.LOOKED_UP].orEmpty(),
                workId = row[BOOK_DETAILS.WORK_ID],
                description = row[BOOK_DETAILS.DESCRIPTION],
                year = row[BOOK_DETAILS.YEAR],
                genres = row[BOOK_DETAILS.GENRES].fromStoredNames(),
                isChosen = row[BOOK_DETAILS.IS_CHOSEN] == true,
                title = row[BOOK_DETAILS.TITLE],
                authors = row[BOOK_DETAILS.AUTHORS].fromStoredNames(),
            )
        }

internal suspend fun DSLContext.findBookAuthors(bookId: MetadataId): List<BookAuthor> =
    select(BOOK_AUTHOR.ID, BOOK_AUTHOR.NAME, BOOK_AUTHOR.BIOGRAPHY, BOOK_AUTHOR.PICTURE_ID)
        .from(BOOK_AUTHOR)
        .join(BOOK_DETAILS_AUTHOR)
        .on(BOOK_DETAILS_AUTHOR.AUTHOR_ID.eq(BOOK_AUTHOR.ID))
        .where(BOOK_DETAILS_AUTHOR.METADATA_ID.eq(bookId))
        .orderBy(BOOK_DETAILS_AUTHOR.PLACE)
        .fetchAsync()
        .await()
        .map { (id, name, biography, pictureId) ->
            BookAuthor(TagId(id!!), name.orEmpty(), biography.orEmpty(), hasPicture = pictureId != null)
        }

internal suspend fun DSLContext.findBookDetailsUrl(bookId: MetadataId): String? =
    findBookDetails(bookId)?.workId?.let { "https://openlibrary.org/works/$it" }
