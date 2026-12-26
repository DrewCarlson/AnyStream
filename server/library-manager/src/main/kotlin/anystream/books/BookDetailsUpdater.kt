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
import anystream.metadata.core.TitleLocks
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
import anystream.music.MatchResult
import anystream.music.MusicCoverReader
import anystream.music.convert
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes

private val FOUND_AGAIN_AFTER = 180.days

/** The first time something is missing, a source can have been busy. */
private val INCOMPLETE_AGAIN_AFTER = 1.days
private val STILL_INCOMPLETE_AGAIN_AFTER = 30.days
private val MISSING_AGAIN_AFTER = 30.days
private val NOT_READY_AGAIN_AFTER = 10.minutes
private val FAILED_AGAIN_AFTER = 30.minutes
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

    /** The answer for a lookup can arrive after a user has chosen another match. */
    private val locks = TitleLocks()

    /**
     * Null when nothing had to be done, or why it has to be tried again.
     *
     * @param isRequested by a user, who can also do this when books aren't looked up on their own.
     */
    suspend fun update(
        book: Metadata,
        isRequested: Boolean = false,
    ): WorkerOutcome.Failure? {
        // It could not be answered when the user asked for it.
        val isWaiting = isRequested || dao.isLookupRequested(book.id)
        if (!isWaiting && !settings.getBoolean(LOOK_UP_BOOKS_SETTING, default = false)) return null
        return locks.withLock(book.id.value) { tryLookUp(book.id, isWaiting) }
    }

    private suspend fun tryLookUp(
        id: MetadataId,
        isWaiting: Boolean,
    ): WorkerOutcome.Failure? {
        val book = metadataDao.find(id) ?: return null
        return try {
            lookUp(book, isWaiting)
            null
        } catch (e: BookNotReadyException) {
            dao.setNextLookup(book.id, Clock.System.now() + maxOf(e.retryAfter, NOT_READY_AGAIN_AFTER), isWaiting)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up {} failed", book.id, e)
            if (isWaiting) dao.setNextLookup(book.id, Clock.System.now() + FAILED_AGAIN_AFTER, isRequested = true)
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

    /** Takes everything about the book from the [match] until another one is chosen, or finds it again without help. */
    suspend fun choose(
        book: Metadata,
        match: BookMatch?,
    ): MatchResult = locks.withLock(book.id.value) { use(book, match) }

    private suspend fun use(
        book: Metadata,
        match: BookMatch?,
    ): MatchResult {
        if (match == null) {
            dao.save(book.id, BookDetails(lookedUp = ""), emptyList())
            images.remove(book.id, ImageType.POSTER, OPEN_LIBRARY)
            refresh(book)
            // The match is reset already, so it is only tried again later when nobody answers.
            tryLookUp(book.id, isWaiting = true)
            val isAnswered = !dao.isLookupRequested(book.id) || dao.find(book.id)?.workId != null
            return if (isAnswered) MatchResult.DONE else MatchResult.LATER
        }
        val found = try {
            catalog.getBook(match.workId) ?: return MatchResult.GONE
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("The details of {} follow later", match.workId, e)
            null
        }
        val details = BookDetails(
            lookedUp = "",
            workId = found?.workId ?: match.workId,
            description = found?.description,
            year = found?.year ?: match.year,
            genres = found?.genres.orEmpty(),
            isChosen = true,
            title = match.title.ifBlank { null },
            authors = match.authors,
        )
        // Without it the cover of another work would stay when the new one can't be loaded.
        images.remove(book.id, ImageType.POSTER, OPEN_LIBRARY)
        if (found == null) {
            dao.save(book.id, details, emptyList())
            refresh(book)
            dao.setNextLookup(book.id, Clock.System.now() + NOT_READY_AGAIN_AFTER, isRequested = true)
            return MatchResult.LATER
        }
        store(book, details, found, known = null, isRequested = true)
        return MatchResult.DONE
    }

    private suspend fun lookUp(
        book: Metadata,
        isRequested: Boolean,
    ) {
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
        store(book, details, found, stored, isRequested)
    }

    private suspend fun store(
        book: Metadata,
        details: BookDetails,
        found: OpenLibraryBook?,
        known: BookDetails?,
        isRequested: Boolean,
    ) {
        var missingAuthorAfter: Duration? = null
        val authorIds = found?.authorIds.orEmpty().filter { authorId ->
            try {
                updateAuthor(authorId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.debug("Looking up the author {} failed", authorId, e)
                missingAuthorAfter = maxOf((e as? BookNotReadyException)?.retryAfter ?: FAILED_AGAIN_AFTER, NOT_READY_AGAIN_AFTER)
                dao.findAuthor(authorId) != null
            }
        }
        dao.save(book.id, details, authorIds)
        refresh(book)
        found?.coverId?.let { updateCover(book.id, it) }
        val hasCover = images.findWithImage(listOf(book.id), ImageType.POSTER).isNotEmpty()
        val isKnown = found?.workId == known?.workId && details.lookedUp == known?.lookedUp
        val nextLookup = when {
            found == null -> MISSING_AGAIN_AFTER
            missingAuthorAfter != null -> missingAuthorAfter
            details.genres.isNotEmpty() && hasCover && (details.description != null || isKnown) -> FOUND_AGAIN_AFTER
            isKnown -> STILL_INCOMPLETE_AGAIN_AFTER
            else -> INCOMPLETE_AGAIN_AFTER
        }
        // The rest can only have been busy.
        dao.setNextLookup(book.id, Clock.System.now() + nextLookup, isRequested && nextLookup <= INCOMPLETE_AGAIN_AFTER)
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

    /** One from the files that is found later is newer, and shown instead. */
    private suspend fun updateCover(
        bookId: MetadataId,
        coverId: Int,
    ) {
        if (images.findAll(bookId, ImageType.POSTER).isNotEmpty()) return
        val image = catalog.loadCover(coverId)?.let { coverReader.convert(it) } ?: return
        images.save(bookId, ImageType.POSTER, ProviderImageBytes(image, "image/jpeg"), OPEN_LIBRARY, coverUrl(coverId))
    }

    private companion object {
        val OPEN_LIBRARY = ProviderId("openlibrary")
    }
}
