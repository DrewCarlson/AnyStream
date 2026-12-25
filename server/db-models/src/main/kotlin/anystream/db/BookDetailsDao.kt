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

import anystream.db.tables.references.BOOK_AUTHOR
import anystream.db.tables.references.BOOK_DETAILS
import anystream.db.tables.references.BOOK_DETAILS_AUTHOR
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.METADATA_FIELD_SOURCE
import anystream.db.tables.references.METADATA_GENRE
import anystream.db.util.fetchCountAsync
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.BookAuthor
import anystream.models.api.MediaField
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.coroutines.reactive.awaitFirstOrNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.serialization.json.Json
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.Field
import org.jooq.impl.DSL
import org.jooq.impl.DSL.notExists
import org.jooq.impl.DSL.selectOne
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

    suspend fun setNextLookup(
        bookId: MetadataId,
        time: Instant,
    ) = db.setNextLookup(bookId, time)
}

internal suspend fun DSLContext.setNextLookup(
    id: MetadataId,
    time: Instant,
) {
    update(METADATA)
        .set(METADATA.NEXT_REFRESH_AT, time.toEpochMilliseconds())
        .where(METADATA.ID.eq(id))
        .awaitFirstOrNull()
}

internal suspend fun DSLContext.findBookDetails(bookId: MetadataId): BookDetails? =
    select(BOOK_DETAILS.LOOKED_UP, BOOK_DETAILS.WORK_ID, BOOK_DETAILS.DESCRIPTION, BOOK_DETAILS.YEAR, BOOK_DETAILS.GENRES)
        .from(BOOK_DETAILS)
        .where(BOOK_DETAILS.METADATA_ID.eq(bookId))
        .fetchAsync()
        .await()
        .firstOrNull()
        ?.let { (lookedUp, workId, description, year, genres) ->
            BookDetails(lookedUp.orEmpty(), workId, description, year, Json.decodeFromString(genres ?: "[]"))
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

/** Puts what was found into the gaps that the files leave. What a user has entered stays, also when it is empty. */
internal suspend fun DSLContext.fillBookDetails(bookId: MetadataId) {
    val details = findBookDetails(bookId)?.takeIf { it.workId != null } ?: return
    if (details.description != null) {
        update(METADATA)
            .set(METADATA.OVERVIEW, details.description)
            .where(METADATA.ID.eq(bookId), METADATA.OVERVIEW.isNull.or(METADATA.OVERVIEW.eq("")), isNotLocked(MediaField.OVERVIEW))
            .awaitFirstOrNull()
    }
    if (details.year != null) {
        update(METADATA)
            .set(METADATA.FIRST_AVAILABLE_AT, LocalDate(details.year, 1, 1).atStartOfDayIn(TimeZone.UTC))
            .where(METADATA.ID.eq(bookId), METADATA.FIRST_AVAILABLE_AT.isNull, isNotLocked(MediaField.RELEASE_DATE))
            .awaitFirstOrNull()
    }
    if (fetchCountAsync(METADATA_GENRE, METADATA_GENRE.METADATA_ID.eq(bookId)) == 0) {
        MusicFileDao(this).addGenres(bookId, details.genres)
    }
}

internal fun isNotLocked(field: MediaField): Condition =
    notExists(
        selectOne()
            .from(METADATA_FIELD_SOURCE)
            .where(
                METADATA_FIELD_SOURCE.METADATA_ID.eq(METADATA.ID),
                METADATA_FIELD_SOURCE.FIELD_NAME.eq(field.name.lowercase()),
                METADATA_FIELD_SOURCE.LOCKED.isTrue,
            ),
    )

/** The time stays as it is, or is null for a book that gets another name and has to be looked up again. */
internal fun nextLookup(
    title: String,
    author: String?,
): Field<Long?> =
    DSL.`when`(
        METADATA.TITLE.eq(title).and(METADATA.ORIGINAL_TITLE.isNotDistinctFrom(author)),
        METADATA.NEXT_REFRESH_AT,
    )
