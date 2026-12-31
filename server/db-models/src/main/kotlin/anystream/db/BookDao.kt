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

import anystream.db.tables.references.BOOK_LINK
import anystream.db.tables.references.BOOK_TITLE
import anystream.db.tables.references.MEDIA_LINK
import anystream.db.tables.references.METADATA
import anystream.db.tables.references.READING_STATE
import anystream.db.util.awaitFirstOrNull
import anystream.di.ServerScope
import anystream.models.ContentAccess
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.UserId
import anystream.models.api.Book
import anystream.models.api.BookAuthor
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.BookSeries
import anystream.models.api.BookSeriesResponse
import anystream.models.api.BooksResponse
import anystream.models.api.ReadingProgress
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.future.await
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.jooq.Condition
import org.jooq.DSLContext
import org.jooq.impl.DSL.select
import kotlin.time.Clock
import kotlin.time.Instant

/** How much of the last chapter has to be read, the end is rarely scrolled to the last line. */
private const val FINISHED_PART = 0.9f

private const val MAX_MORE_BOOKS = 20

private val byNumber = compareBy<Book, Double?>(nullsLast()) { it.number?.toDoubleOrNull() }.thenBy { it.title.toSortText() }

/** The books with a file to read that a user can see, and where they continue to read. */
@SingleIn(ServerScope::class)
@Inject
class BookDao(
    private val db: DSLContext,
    private val metadataDao: MetadataDao,
    private val tagsDao: TagsDao,
    private val mediaLinkDao: MediaLinkDao,
) {
    /**
     * @param series Only the books of this series, in their order.
     * @param limit 0 for all books after [offset].
     */
    suspend fun findBooks(
        libraryId: LibraryId,
        access: ContentAccess,
        userId: UserId,
        query: LibraryQuery = LibraryQuery(),
        series: String? = null,
        limit: Int = 0,
        offset: Int = 0,
    ): BooksResponse {
        if (series != null) {
            val books = findSeriesBooks(series, access, userId, libraryId)
            return BooksResponse(books.page(limit, offset), books.size)
        }
        val titles = metadataDao.findLibraryTitles(MediaType.BOOK, libraryId, access, query, userId)
        return BooksResponse(
            books = findBooksById(titles.page(limit, offset).map(LibraryTitle::id), userId),
            total = titles.size,
        )
    }

    /** From A to Z, or from Z to A when [descending]. */
    suspend fun findSeries(
        libraryId: LibraryId,
        access: ContentAccess,
        descending: Boolean = false,
        limit: Int = 0,
        offset: Int = 0,
    ): BookSeriesResponse {
        val series = findBooks(BOOK_TITLE.SERIES.isNotNull.and(METADATA.ID.`in`(playableTitleIds(access, libraryId))))
            .groupBy { it.series.orEmpty() }
            .map { (name, books) ->
                val sorted = books.sortedWith(byNumber)
                BookSeries(
                    name = name,
                    // Comics often have another one for every issue.
                    author = books.map(Book::author).distinct().singleOrNull(),
                    bookCount = books.size,
                    coverId = sorted.firstNotNullOfOrNull(Book::coverId),
                )
            }
        val byName = compareBy<BookSeries>({ it.name.toSortText() }, BookSeries::name)
        return BookSeriesResponse(
            series = series.sortedWith(if (descending) byName.reversed() else byName).page(limit, offset),
            total = series.size,
        )
    }

    /** Null when the user can't see it. */
    suspend fun findBook(
        bookId: MetadataId,
        access: ContentAccess,
        userId: UserId,
    ): BookResponse? {
        val files = findFiles(bookId, access).ifEmpty { return null }
        val book = findBooksById(listOf(bookId), userId).firstOrNull() ?: return null
        val title = db
            .selectFrom(BOOK_TITLE)
            .where(BOOK_TITLE.METADATA_ID.eq(bookId))
            .awaitFirstOrNull()
        val series = book.series?.let { findSeriesBooks(it, access, userId) }.orEmpty()
        return BookResponse(
            book = book,
            files = files,
            description = metadataDao.find(bookId)?.overview.orEmpty(),
            genres = tagsDao.findGenresForMetadata(bookId).sortedBy { it.name.lowercase() },
            libraryId = mediaLinkDao.findLibraryId(bookId, access),
            series = series,
            aboutAuthors = db.findBookAuthors(bookId),
            detailsUrl = db.findBookDetailsUrl(bookId),
            personalRating = PersonalRating(UserRatingDao(db).find(userId, bookId)),
            averageRating = UserRatingDao(db).findAverage(bookId),
            publisher = title?.publisher,
            language = title?.language,
            isbn = title?.isbn,
            audiobookId = db.findOtherEdition(bookId, MediaType.AUDIOBOOK, access),
            moreByAuthor = book.authors
                .firstOrNull()
                ?.let { findByAuthor(it, access, userId) }
                .orEmpty()
                .filter { other -> other.id != bookId && series.none { it.id == other.id } }
                .take(MAX_MORE_BOOKS),
        )
    }

    /** The books that [name] wrote alone or with others, the newest first. */
    suspend fun findByAuthor(
        name: String,
        access: ContentAccess,
        userId: UserId?,
    ): List<Book> {
        val books = findBooks(METADATA.ORIGINAL_TITLE.containsIgnoreCase(name).and(METADATA.ID.`in`(playableTitleIds(access))))
            .filter { it.author?.hasAuthor(name) == true }
        val progress = findProgress(userId, books.map(Book::id))
        return books
            .sortedWith(compareByDescending<Book, Int?>(nullsFirst()) { it.year }.thenBy { it.title.toSortText() })
            .map { it.copy(progress = progress[it.id]) }
    }

    /** What is known about the author of one of [bookIds] who is called [name]. */
    suspend fun findAuthor(
        name: String,
        bookIds: List<MetadataId>,
    ): BookAuthor? =
        bookIds.firstNotNullOfOrNull { id ->
            db.findBookAuthors(id).firstOrNull { it.name.equals(name, ignoreCase = true) }
        }

    /** The files to read a book in that the user can see, the best one first. */
    suspend fun findFiles(
        bookId: MetadataId,
        access: ContentAccess,
    ): List<BookFile> = findFiles(listOf(bookId), access)[bookId].orEmpty()

    /** Like the other one for several books, those without a file are left out. */
    suspend fun findFiles(
        bookIds: List<MetadataId>,
        access: ContentAccess,
    ): Map<MetadataId, List<BookFile>> =
        db
            .select(BOOK_LINK.MEDIA_LINK_ID, BOOK_LINK.INFO, MEDIA_LINK.FILE_PATH, MEDIA_LINK.SIZE_BYTES, MEDIA_LINK.METADATA_ID)
            .from(BOOK_LINK)
            .join(MEDIA_LINK)
            .on(MEDIA_LINK.ID.eq(BOOK_LINK.MEDIA_LINK_ID))
            .where(MEDIA_LINK.METADATA_ID.`in`(bookIds), isPresent(), access.allowsFile())
            .fetchAsync()
            .await()
            .map { (id, json, path, size, bookId) ->
                val info = decodeBookInfo(json!!)
                bookId!! to BookFile(
                    mediaLinkId = id!!,
                    format = info.format,
                    name = path.orEmpty().substringAfterLast('/').substringAfterLast('\\'),
                    sizeBytes = size,
                    length = info.length,
                    isRightToLeft = info.isRightToLeft,
                    isConverted = info.isConverted,
                    hasPages = info.format != BookFormat.EPUB && info.length > 0,
                )
            }.groupBy({ (bookId) -> bookId }, { (_, file) -> file })
            .mapValues { (_, files) -> files.sortedWith(compareBy(BookFile::format, BookFile::isConverted, BookFile::name)) }

    suspend fun findRecentBooks(
        limit: Int,
        access: ContentAccess,
        userId: UserId,
    ): List<Book> = findBooksById(metadataDao.findRecentlyAdded(MediaType.BOOK, limit, access).map { it.id }, userId)

    /** The books that the user has begun and those that follow in their series, last read first. */
    suspend fun findCurrentlyReading(
        limit: Int,
        access: ContentAccess,
        userId: UserId,
    ): List<Book> {
        val begun = db
            .select(READING_STATE.METADATA_ID, READING_STATE.UPDATED_AT)
            .from(READING_STATE)
            .where(
                READING_STATE.USER_ID.eq(userId),
                READING_STATE.IS_FINISHED.isFalse,
                hasTitleFile(access, titleId = READING_STATE.METADATA_ID),
            ).orderBy(READING_STATE.UPDATED_AT.desc())
            .limit(limit)
            .fetchAsync()
            .await()
            .map { (id, time) -> id!! to time!! }
        val next = findNextBooks(access, userId)
        val nextSince = next.toMap()
        val ids = (begun + next).sortedByDescending { (_, time) -> time }.map { (id) -> id }
        return findBooksById(ids.take(limit), userId).map { it.copy(nextSince = nextSince[it.id]) }
    }

    private suspend fun findNextBooks(
        access: ContentAccess,
        userId: UserId,
    ): List<Pair<MetadataId, Instant>> {
        val finishedSeries = select(BOOK_TITLE.SERIES)
            .from(BOOK_TITLE)
            .join(READING_STATE)
            .on(READING_STATE.METADATA_ID.eq(BOOK_TITLE.METADATA_ID))
            .where(READING_STATE.USER_ID.eq(userId), READING_STATE.IS_FINISHED.isTrue, BOOK_TITLE.SERIES.isNotNull)
        val books = findBooks(BOOK_TITLE.SERIES.`in`(finishedSeries).and(METADATA.ID.`in`(playableTitleIds(access))))
        val progress = findProgress(userId, books.map(Book::id))
        return findNextInSeries(
            books.map { book ->
                val state = progress[book.id]
                SeriesBook(book.id, book.series.orEmpty(), book.number, state?.updatedAt, isFinished = state?.isFinished == true)
            },
        )
    }

    /** In the order of [ids], those that don't exist are left out. */
    suspend fun findBooksById(
        ids: List<MetadataId>,
        userId: UserId?,
    ): List<Book> {
        if (ids.isEmpty()) return emptyList()
        val books = findBooks(METADATA.ID.`in`(ids)).associateBy(Book::id)
        val progress = findProgress(userId, ids)
        return ids.mapNotNull { id -> books[id]?.copy(progress = progress[id]) }
    }

    private suspend fun findSeriesBooks(
        series: String,
        access: ContentAccess,
        userId: UserId,
        libraryId: LibraryId? = null,
    ): List<Book> {
        val books = findBooks(BOOK_TITLE.SERIES.eq(series).and(METADATA.ID.`in`(playableTitleIds(access, libraryId))))
        val progress = findProgress(userId, books.map(Book::id))
        return books.sortedWith(byNumber).map { it.copy(progress = progress[it.id]) }
    }

    private suspend fun findBooks(condition: Condition): List<Book> =
        db
            .select(
                METADATA.ID,
                METADATA.TITLE,
                METADATA.ORIGINAL_TITLE,
                METADATA.FIRST_AVAILABLE_AT,
                BOOK_TITLE.SERIES,
                BOOK_TITLE.SERIES_NUMBER,
                hasPoster(),
            ).from(METADATA)
            .join(BOOK_TITLE)
            .on(BOOK_TITLE.METADATA_ID.eq(METADATA.ID))
            .where(condition)
            .fetchAsync()
            .await()
            .map { (id, title, author, releasedAt, series, number, isCovered) ->
                Book(
                    id = id!!,
                    title = title.orEmpty(),
                    author = author,
                    series = series,
                    number = number,
                    year = releasedAt?.toLocalDateTime(TimeZone.UTC)?.year,
                    coverId = id.takeIf { isCovered },
                )
            }

    private suspend fun findProgress(
        userId: UserId?,
        ids: List<MetadataId>,
    ): Map<MetadataId, ReadingProgress> {
        if (userId == null || ids.isEmpty()) return emptyMap()
        return db
            .selectFrom(READING_STATE)
            .where(READING_STATE.USER_ID.eq(userId), READING_STATE.METADATA_ID.`in`(ids))
            .fetchAsync()
            .await()
            .associate { row ->
                row[READING_STATE.METADATA_ID]!! to ReadingProgress(
                    position = row[READING_STATE.POSITION] ?: 0,
                    part = (row[READING_STATE.PART] ?: 0.0).toFloat(),
                    progress = (row[READING_STATE.PROGRESS] ?: 0.0).toFloat(),
                    isFinished = row[READING_STATE.IS_FINISHED] == true,
                    mediaLinkId = row[READING_STATE.MEDIA_LINK_ID],
                    updatedAt = row[READING_STATE.UPDATED_AT],
                )
            }
    }

    /**
     * Remembers the page or chapter [position] of [file].
     *
     * @param part How much of a chapter is read.
     */
    suspend fun saveProgress(
        userId: UserId,
        bookId: MetadataId,
        file: BookFile,
        position: Int,
        part: Float,
    ): ReadingProgress {
        val last = (file.length - 1).coerceAtLeast(0)
        val page = if (file.length == 0) position.coerceAtLeast(0) else position.coerceIn(0, last)
        // A page is read as soon as it is shown.
        val partRead = if (file.format == BookFormat.EPUB) part.takeIf(Float::isFinite)?.coerceIn(0f, 1f) ?: 0f else 1f
        val progress = if (file.length == 0) 0f else (page + partRead) / file.length
        val saved = ReadingProgress(
            position = page,
            part = if (file.format == BookFormat.EPUB) partRead else 0f,
            progress = progress,
            isFinished = file.length > 0 && page == last && partRead >= FINISHED_PART,
            mediaLinkId = file.mediaLinkId,
            updatedAt = Clock.System.now(),
        )
        store(userId, bookId, saved)
        return saved
    }

    /** Marks a book as read, or forgets that it was opened. */
    suspend fun setFinished(
        userId: UserId,
        bookId: MetadataId,
        isFinished: Boolean,
    ) {
        if (isFinished) {
            store(userId, bookId, ReadingProgress(progress = 1f, isFinished = true, updatedAt = Clock.System.now()))
        } else {
            db
                .deleteFrom(READING_STATE)
                .where(READING_STATE.USER_ID.eq(userId), READING_STATE.METADATA_ID.eq(bookId))
                .awaitFirstOrNull()
        }
    }

    private suspend fun store(
        userId: UserId,
        bookId: MetadataId,
        state: ReadingProgress,
    ) {
        val values = mapOf(
            READING_STATE.MEDIA_LINK_ID to state.mediaLinkId,
            READING_STATE.POSITION to state.position,
            READING_STATE.PART to state.part.toDouble(),
            READING_STATE.PROGRESS to state.progress.toDouble(),
            READING_STATE.IS_FINISHED to state.isFinished,
            READING_STATE.UPDATED_AT to state.updatedAt,
        )
        db
            .insertInto(READING_STATE)
            .set(READING_STATE.USER_ID, userId)
            .set(READING_STATE.METADATA_ID, bookId)
            .set(values)
            .onConflict(READING_STATE.USER_ID, READING_STATE.METADATA_ID)
            .doUpdate()
            .set(values)
            .awaitFirstOrNull()
    }
}
