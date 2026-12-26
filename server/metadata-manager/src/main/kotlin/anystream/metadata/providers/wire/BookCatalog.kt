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
package anystream.metadata.providers.wire

import anystream.db.ASK_WIRE_FOR_BOOKS_SETTING
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.metadata.providers.openlibrary.OpenLibrary
import anystream.metadata.providers.openlibrary.OpenLibraryAuthor
import anystream.metadata.providers.openlibrary.OpenLibraryBook
import anystream.metadata.providers.openlibrary.OpenLibraryCover
import anystream.metadata.providers.openlibrary.OpenLibraryMatch
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.slf4j.LoggerFactory
import wire.client.WireApiClient
import wire.models.WIRE_CERTAIN_SCORE
import wire.models.WireBook
import wire.models.WireBookEdition
import wire.models.WirePicture
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

private const val MAX_AUTHORS = 5
private const val MAX_GENRES = 5
private val AUTHORS_AGAIN_AFTER = 1.minutes
private val WORK_ID = Regex("OL\\d+W")
private val PICTURE_ID = Regex("https://covers\\.openlibrary\\.org/[ab]/id/(\\d+)-.*")

/** Wire is still loading the answer or can't be reached for a while, and Open Library doesn't know the book. */
class BookNotReadyException(
    val retryAfter: Duration,
) : Exception()

/**
 * Books and their authors from Wire if that is turned on, or from Open Library when Wire doesn't know them or can't be
 * reached. Both name them by their ids at Open Library.
 */
@SingleIn(ServerScope::class)
@Inject
class BookCatalog(
    private val wire: WireApiClient,
    private val openLibrary: OpenLibrary,
    private val settings: SettingsDao,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** When Wire had no answer the last time, which can take 30 seconds for each question. */
    @Volatile
    private var failedAt = Instant.DISTANT_PAST

    /**
     * Null when no book certainly is the same one.
     *
     * @throws BookNotReadyException
     */
    suspend fun findBook(
        title: String,
        author: String,
        isbn: String?,
    ): OpenLibraryBook? =
        askBoth(
            wire = { isbn?.let { findByIsbn(it) } ?: findByName(title, author) },
            openLibrary = { openLibrary.findBook(title, author, isbn) },
        )

    /**
     * What could be meant, the best one first.
     *
     * @param author can be empty.
     */
    suspend fun search(
        title: String,
        author: String,
    ): List<OpenLibraryMatch> =
        askWire {
            wire
                .searchBooks(title, author.ifBlank { null })
                .results
                .filter { WORK_ID.matches(it.key) }
                .map { found ->
                    OpenLibraryMatch(
                        workId = found.key,
                        title = found.title,
                        authors = found.authors.map { it.name },
                        year = found.year,
                        coverId = found.pictureUrl?.let(::findPictureId),
                    )
                }.ifEmpty { null }
        } ?: openLibrary.search(title, author)

    /**
     * Null when it doesn't exist anymore.
     *
     * @throws BookNotReadyException
     */
    suspend fun getBook(workId: String): OpenLibraryBook? =
        askBoth(wire = { wire.getBook(workId)?.toBook() }, openLibrary = { openLibrary.getBook(workId) })

    suspend fun getAuthor(authorId: String): OpenLibraryAuthor? {
        // A book can have several, that would take too long.
        val isWireSlow = Clock.System.now() - failedAt < AUTHORS_AGAIN_AFTER
        val author = if (isWireSlow) null else askWire { wire.getAuthor(authorId) }
        return author?.run { OpenLibraryAuthor(name, biographies.toPlainText(), pictures.findId()) } ?: openLibrary.getAuthor(authorId)
    }

    /** The covers of a book and of its editions. */
    suspend fun findCovers(workId: String): List<OpenLibraryCover> {
        val covers = askWire { wire.getBook(workId) }?.run {
            (pictures.findIds().map { OpenLibraryCover(it) } + editions.flatMap { it.toCovers() }).ifEmpty { null }
        }
        return covers?.distinctBy(OpenLibraryCover::id) ?: openLibrary.findCovers(workId)
    }

    /** Null when it can't be loaded. */
    suspend fun loadCover(id: Int): ByteArray? = openLibrary.loadCover(id)

    suspend fun loadAuthorPicture(id: Int): ByteArray? = openLibrary.loadAuthorPicture(id)

    private suspend fun findByIsbn(isbn: String): OpenLibraryBook? {
        val edition = wire.getBookEdition(isbn) ?: return null
        val workId = edition.book?.openLibraryId ?: return null
        val book = wire.getBook(workId)?.toBook() ?: return null
        return book.copy(year = book.year ?: edition.year, coverId = edition.pictures.findId() ?: book.coverId)
    }

    private suspend fun findByName(
        title: String,
        author: String,
    ): OpenLibraryBook? {
        if (title.isBlank() || author.isBlank()) return null
        val match = wire
            .searchBooks(title, author)
            .results
            .firstOrNull()
            ?.takeIf { it.score >= WIRE_CERTAIN_SCORE } ?: return null
        return wire.getBook(match.key)?.toBook()
    }

    private suspend fun askBoth(
        wire: suspend () -> OpenLibraryBook?,
        openLibrary: suspend () -> OpenLibraryBook?,
    ): OpenLibraryBook? {
        var retryAfter: Duration? = null
        val book = askWire(onFailure = { retryAfter = it.lookUpAgainAfter() }, question = wire) ?: openLibrary()
        // Wire can still know it.
        if (book == null) retryAfter?.let { throw BookNotReadyException(it) }
        return book
    }

    private suspend fun <T> askWire(
        onFailure: (Exception) -> Unit = {},
        question: suspend () -> T?,
    ): T? {
        if (!settings.getBoolean(ASK_WIRE_FOR_BOOKS_SETTING, default = false)) return null
        return try {
            question()
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            failedAt = Clock.System.now()
            onFailure(e)
            logger.debug("Wire has no answer, asking Open Library", e)
            null
        }
    }
}

/** Null for a recording that Open Library doesn't know. */
private fun WireBook.toBook(): OpenLibraryBook? =
    openLibraryId?.let { workId ->
        OpenLibraryBook(
            workId = workId,
            description = descriptions.toPlainText(),
            genres = genres.take(MAX_GENRES),
            year = year,
            coverId = pictures.findId(),
            authorIds = authors.mapNotNull { it.openLibraryId }.distinct().take(MAX_AUTHORS),
        )
    }

/** Only of pictures at Open Library. Apps can't show the credit yet that others need. */
private fun List<WirePicture>.findId(): Int? = findIds().firstOrNull()

private fun WireBookEdition.toCovers(): List<OpenLibraryCover> = pictures.findIds().map { OpenLibraryCover(it, language) }

private fun List<WirePicture>.findIds(): List<Int> = mapNotNull { findPictureId(it.url) }

private fun findPictureId(url: String): Int? =
    PICTURE_ID
        .matchEntire(url)
        ?.groupValues
        ?.get(1)
        ?.toIntOrNull()
