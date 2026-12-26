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
import anystream.db.AudiobookFileDao
import anystream.db.BookDetails
import anystream.db.BookDetailsDao
import anystream.db.BookFileDao
import anystream.db.LOOK_UP_BOOKS_SETTING
import anystream.db.SettingsDao
import anystream.db.StoredBookAuthor
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.metadata.providers.openlibrary.coverUrl
import anystream.metadata.providers.wire.BookCatalog
import anystream.models.ImageType
import anystream.models.MediaKind
import anystream.models.Metadata
import anystream.models.MetadataId
import anystream.models.api.BookFormat
import anystream.music.MusicCoverReader
import anystream.music.convert
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private val FOUND_AGAIN_AFTER = 180.days
private val MISSING_AGAIN_AFTER = 30.days
private val AUTHOR_AGAIN_AFTER = 90.days

/** Open Library knows few single issues, and would answer with other books of that name. */
private val COMIC_AGAIN_AFTER = 365.days

/** Fills the gaps in what the files of a book tell with what is known online. */
@SingleIn(ServerScope::class)
@Inject
class BookDetailsUpdater(
    private val dao: BookDetailsDao,
    private val bookFiles: BookFileDao,
    private val audiobookFiles: AudiobookFileDao,
    private val settings: SettingsDao,
    private val catalog: BookCatalog,
    private val books: BookLibrary,
    private val audiobooks: AudiobookLibrary,
    private val images: MetadataImageStore,
    private val coverReader: MusicCoverReader,
    private val authorImages: BookAuthorImages,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Null when nothing had to be done, or why it has to be tried again. */
    suspend fun update(book: Metadata): WorkerOutcome.Failure? {
        if (!settings.getBoolean(LOOK_UP_BOOKS_SETTING, default = false)) return null
        return try {
            lookUp(book)
            null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.debug("Looking up {} failed", book.id, e)
            WorkerOutcome.Failure.ProviderFailure(providerId = OPEN_LIBRARY.value, cause = e)
        }
    }

    private suspend fun lookUp(book: Metadata) {
        val now = Clock.System.now()
        val files = if (book.mediaKind == MediaKind.BOOK) bookFiles.findFiles(book.id).map { (_, info) -> info } else emptyList()
        if (files.firstOrNull()?.format == BookFormat.COMIC) return dao.setNextLookup(book.id, now + COMIC_AGAIN_AFTER)
        val isbn = files.firstNotNullOfOrNull { it.isbn }
            ?: audiobookFiles.findByBook(book.id).firstNotNullOfOrNull { it.tags.isbn }
        val title = book.title.orEmpty()
        val author = book.originalTitle.orEmpty()
        val lookedUp = listOf(isbn.orEmpty(), title, author).joinToString("|")
        val known = dao.find(book.id)?.takeIf { it.lookedUp == lookedUp }
        val found = known?.workId?.let { catalog.getBook(it) } ?: catalog.findBook(title, author, isbn)
        val details = BookDetails(
            lookedUp = lookedUp,
            workId = found?.workId,
            description = found?.description,
            // The answer for a known one doesn't have what the search told.
            year = found?.run { year ?: known?.year },
            genres = found?.genres.orEmpty(),
        )
        dao.save(book.id, details, found?.authorIds.orEmpty().filter { updateAuthor(it) })
        if (book.mediaKind == MediaKind.BOOK) books.refresh(book.id) else audiobooks.refresh(book.id)
        found?.coverId?.let { addMissingCover(book.id, it) }
        dao.setNextLookup(book.id, now + if (found == null) MISSING_AGAIN_AFTER else FOUND_AGAIN_AFTER)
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
    private suspend fun addMissingCover(
        bookId: MetadataId,
        coverId: Int,
    ) {
        if (images.findWithImage(listOf(bookId), ImageType.POSTER).isNotEmpty()) return
        val image = catalog.loadCover(coverId)?.let { coverReader.convert(it) } ?: return
        images.save(bookId, ImageType.POSTER, ProviderImageBytes(image, "image/jpeg"), OPEN_LIBRARY, coverUrl(coverId))
    }

    private companion object {
        val OPEN_LIBRARY = ProviderId("openlibrary")
    }
}
