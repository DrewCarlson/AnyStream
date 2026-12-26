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
package anystream.books

import anystream.audiobook.AudiobookLibrary
import anystream.commands.WorkerOutcome
import anystream.db.BookDetails
import anystream.db.BookDetailsDao
import anystream.db.BookFileDao
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.MetadataDao
import anystream.db.SettingsDao
import anystream.db.StoredBookAuthor
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.providers.openlibrary.OpenLibraryBook
import anystream.metadata.providers.openlibrary.OpenLibraryMatch
import anystream.metadata.providers.openlibrary.coverUrl
import anystream.metadata.providers.wire.BookCatalog
import anystream.metadata.providers.wire.BookNotReadyException
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.BookFormat
import anystream.models.api.BookMatch
import anystream.music.MusicCoverReader
import anystream.music.convert
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private val FOUND_AGAIN_AFTER = 180.days
private val MISSING_AGAIN_AFTER = 30.days
private val NOT_READY_AGAIN_AFTER = 10.minutes
private val AUTHOR_AGAIN_AFTER = 90.days

/** Open Library knows few single issues, and would answer with other books of that name. */
private val COMIC_AGAIN_AFTER = 365.days

/** Fills the gaps in what the files of a book tell with what is known online. */
@SingleIn(ServerScope::class)
@Inject
class BookDetailsUpdater(
    private val dao: BookDetailsDao,
    private val metadataDao: MetadataDao,
    private val bookFiles: BookFileDao,
    private val settings: SettingsDao,
    private val catalog: BookCatalog,
    private val books: BookLibrary,
    private val audiobooks: AudiobookLibrary,
    private val images: MetadataImageStore,
    private val coverReader: MusicCoverReader,
    private val authorImages: BookAuthorImages,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /**
     * Null when nothing had to be done, or why it has to be tried again.
     *
     * @param isRequested by a user, who can also do this when books aren't looked up on their own.
     */
    suspend fun update(
        book: Metadata,
        isRequested: Boolean = false,
    ): WorkerOutcome.Failure? {
        if (!isRequested && !settings.getBoolean(LOOK_UP_BOOKS_SETTING, default = false)) return null
        return try {
            lookUp(book)
            null
        } catch (e: BookNotReadyException) {
            dao.setNextLookup(book.id, Clock.System.now() + maxOf(e.retryAfter, NOT_READY_AGAIN_AFTER))
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up {} failed", book.id, e)
            WorkerOutcome.Failure.ProviderFailure(providerId = OPEN_LIBRARY.value, cause = e)
        }
    }

    /**
     * What the book could be. A user asks for this, so it doesn't matter whether books are looked up on their own.
     *
     * @param author can be empty.
     * @throws java.io.IOException when nobody answers.
     */
    suspend fun findMatches(
        title: String,
        author: String,
    ): List<OpenLibraryMatch> = catalog.search(title, author)

    /**
     * Takes everything about the book from the [match] until another one is chosen, or finds it again without help.
     *
     * @return false when there is no such work anymore.
     * @throws java.io.IOException when nobody answers.
     */
    suspend fun choose(
        book: Metadata,
        match: BookMatch?,
    ): Boolean {
        if (match == null) {
            dao.save(book.id, BookDetails(lookedUp = ""), emptyList())
            images.remove(book.id, ImageType.POSTER, OPEN_LIBRARY)
            refresh(book)
            lookUpAgain(metadataDao.find(book.id) ?: return false)
            return true
        }
        val found = catalog.getBook(match.workId) ?: return false
        val details = BookDetails(
            lookedUp = "",
            workId = found.workId,
            description = found.description,
            year = found.year ?: match.year,
            genres = found.genres,
            isChosen = true,
            title = match.title.ifBlank { null },
            authors = match.authors,
        )
        store(book, details, found, replacesCover = true)
        return true
    }

    /** The match is reset already, so it is only tried again later when nobody answers. */
    private suspend fun lookUpAgain(book: Metadata) {
        if (update(book) != null) dao.setNextLookup(book.id, Clock.System.now() + NOT_READY_AGAIN_AFTER)
    }

    private suspend fun lookUp(book: Metadata) {
        val now = Clock.System.now()
        val files = if (book.mediaKind == MediaKind.BOOK) bookFiles.findFiles(book.id).map { (_, info) -> info } else emptyList()
        val stored = dao.find(book.id)
        val isChosen = stored?.isChosen == true
        if (files.firstOrNull()?.format == BookFormat.COMIC && !isChosen) return dao.setNextLookup(book.id, now + COMIC_AGAIN_AFTER)
        val isbn = dao.findIsbn(book.id)?.let(::parseIsbn)
        val title = book.title.orEmpty()
        val author = book.originalTitle.orEmpty()
        val lookedUp = listOf(isbn.orEmpty(), title, author).joinToString("|")
        val known = stored?.takeIf { isChosen || it.lookedUp == lookedUp }
        val knownBook = known?.workId?.let { catalog.getBook(it) }
        // Another one would replace what the user has chosen.
        if (isChosen && knownBook == null) return dao.setNextLookup(book.id, now + MISSING_AGAIN_AFTER)
        val found = knownBook ?: catalog.findBook(title, author, isbn)
        val details = BookDetails(
            lookedUp = lookedUp,
            workId = found?.workId,
            description = found?.description,
            // The answer for a known one doesn't have what the search told.
            year = found?.run { year ?: known?.year },
            genres = found?.genres.orEmpty(),
            isChosen = isChosen,
            title = known?.title,
            authors = known?.authors.orEmpty(),
        )
        store(book, details, found, replacesCover = false)
    }

    private suspend fun store(
        book: Metadata,
        details: BookDetails,
        found: OpenLibraryBook?,
        replacesCover: Boolean,
    ) {
        dao.save(book.id, details, found?.authorIds.orEmpty().filter { updateAuthor(it) })
        refresh(book)
        found?.coverId?.let { updateCover(book.id, it, replacesCover) }
        dao.setNextLookup(book.id, Clock.System.now() + if (found == null) MISSING_AGAIN_AFTER else FOUND_AGAIN_AFTER)
    }

    private suspend fun refresh(book: Metadata) {
        if (book.mediaKind == MediaKind.BOOK) books.refresh(book.id) else audiobooks.refresh(book.id)
    }

    /** False when there is no such author. */
    private suspend fun updateAuthor(authorId: String): Boolean {
        val now = Clock.System.now()
        val known = dao.findAuthor(authorId)
        // The picture is deleted while the author has no book.
        val isComplete = known?.pictureId?.let { authorImages.find(authorId, it) != null } ?: true
        if (known != null && isComplete && known.loadedAt > now - AUTHOR_AGAIN_AFTER) return true
        val author = catalog.getAuthor(authorId) ?: return known != null
        val pictureId = author.pictureId?.takeIf { id ->
            authorImages.find(authorId, id) != null ||
                catalog.loadAuthorPicture(id)?.let { authorImages.save(authorId, id, it) } == true
        }
        dao.saveAuthor(StoredBookAuthor(authorId, author.name, author.biography.orEmpty(), pictureId, now))
        return true
    }

    /**
     * One from the files that is found later is newer, and shown instead.
     *
     * @param replacesFound whether the one that was found before can be the one of another book.
     */
    private suspend fun updateCover(
        bookId: MetadataId,
        coverId: Int,
        replacesFound: Boolean,
    ) {
        val sources = images.findAll(bookId, ImageType.POSTER).map { it.source }
        if (sources.any { it != OPEN_LIBRARY } || (sources.isNotEmpty() && !replacesFound)) return
        val image = catalog.loadCover(coverId)?.let { coverReader.convert(it) } ?: return
        images.save(bookId, ImageType.POSTER, ProviderImageBytes(image, "image/jpeg"), OPEN_LIBRARY, coverUrl(coverId))
    }

    private companion object {
        val OPEN_LIBRARY = ProviderId("openlibrary")
    }
}
