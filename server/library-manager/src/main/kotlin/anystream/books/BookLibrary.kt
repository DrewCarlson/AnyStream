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
package anystream.books

import anystream.commands.WorkerOutcome
import anystream.db.BookFileDao
import anystream.db.BookInfo
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.di.ServerScope
import anystream.media.BOOK_EXTENSIONS
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.models.ContentAccess
import anystream.models.ImageType
import anystream.models.LibraryId
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.models.api.BookFormat
import anystream.music.MusicCoverReader
import anystream.music.convert
import anystream.music.findFolderNames
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.extension

/** Like a provider, so that the newest picture is shown. */
private val SOURCE = ProviderId("book")

sealed interface BookFileResult {
    data class Added(
        val bookId: MetadataId,
    ) : BookFileResult

    /** The file was renamed or removed while it was read, another job reads it again. */
    data object Outdated : BookFileResult

    data class Unreadable(
        val reason: String,
    ) : BookFileResult
}

/** Finds out which books the files of book libraries are. A book can have several files in different formats. */
@SingleIn(ServerScope::class)
@Inject
class BookLibrary(
    private val dao: BookFileDao,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val reader: BookReader,
    private val images: MetadataImageStore,
    private val coverReader: MusicCoverReader,
    private val fs: FileSystem,
) {
    /** Files of one book are read at the same time. */
    private val lock = Mutex()

    /** Read [link] and link it to its book, which replaces another one that it had before. */
    suspend fun add(link: MediaLink): BookFileResult {
        val path = link.filePath?.let(fs::getPath) ?: return BookFileResult.Outdated
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return BookFileResult.Outdated
        val book = try {
            reader.read(path, libraryDao.findFolderNames(path, directory))
        } catch (e: BookException) {
            return BookFileResult.Unreadable(e.message.orEmpty())
        }
        val bookId = lock.withLock {
            // A part of it would leave books without files behind.
            withContext(NonCancellable) { place(link, path, book.info, directory.libraryId) }
        } ?: return BookFileResult.Outdated
        book.cover?.let { saveCover(bookId, link, it) }
        return BookFileResult.Added(bookId)
    }

    /** Read [link] again after an update of the server. It stays with its book, and nothing changes when it can't be read. */
    suspend fun reread(link: MediaLink) {
        val path = link.filePath?.let(fs::getPath) ?: return
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return
        val book = try {
            reader.read(path, libraryDao.findFolderNames(path, directory))
        } catch (_: BookException) {
            return
        }
        lock.withLock {
            withContext(NonCancellable) {
                val bookId = mediaLinkDao.findById(link.id)?.takeIf { it.filePath == link.filePath }?.metadataId ?: return@withContext
                dao.save(link.id, book.info)
                describe(bookId, directory.libraryId)
            }
        }
    }

    /** Describe a book again after more was found out about it. */
    suspend fun refresh(bookId: MetadataId) {
        val libraryId = mediaLinkDao.findLibraryId(bookId, ContentAccess.All) ?: return
        lock.withLock {
            withContext(NonCancellable) { describe(bookId, libraryId) }
        }
    }

    private suspend fun place(
        link: MediaLink,
        path: Path,
        info: BookInfo,
        libraryId: LibraryId,
    ): MetadataId? {
        val current = mediaLinkDao.findById(link.id)?.takeIf { it.filePath == link.filePath } ?: return null
        val old = current.metadataId
        val key = keyOf(info, libraryId)
        val bookId = dao.findByPaths(pathsInOtherFormats(path), libraryId)
            ?: dao.findByKey(key)
            // What users have read has to stay when the names in a file are corrected.
            ?: old?.takeIf { dao.countFiles(it) == 1 }
            ?: dao.create(key, info)
        if (!mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, bookId, bookId, filePath = link.filePath))) {
            dao.removeUnused(bookId)
            return null
        }
        dao.save(link.id, info)
        describe(bookId, libraryId)
        if (old != null && old != bookId) {
            describe(old, libraryId)
            dao.removeUnused(old, replacement = bookId)
        }
        return bookId
    }

    /** `Title.epub` and `Title.pdf` are the same book, although a PDF often says nothing about itself. */
    private fun pathsInOtherFormats(path: Path): List<String> {
        val base = path.toString().removeSuffix(path.extension)
        return (BOOK_EXTENSIONS - path.extension.lowercase()).map { base + it }
    }

    /** The best file describes the book, the others fill its gaps. */
    private suspend fun describe(
        bookId: MetadataId,
        libraryId: LibraryId,
    ) {
        val infos = dao.findFiles(bookId).map { (_, info) -> info }.ifEmpty { return }
        val info = infos.reduce { best, other ->
            best.copy(
                author = best.author ?: other.author,
                series = best.series ?: other.series,
                number = best.number ?: other.number.takeIf { best.series == null },
                year = best.year ?: other.year,
                genres = best.genres.ifEmpty { other.genres },
                description = best.description.ifEmpty { other.description },
                isbn = best.isbn ?: other.isbn,
                publisher = best.publisher ?: other.publisher,
                language = best.language ?: other.language,
            )
        }
        dao.update(bookId, keyOf(infos.first(), libraryId), info)
    }

    private fun keyOf(
        info: BookInfo,
        libraryId: LibraryId,
    ): String =
        listOfNotNull(
            info.author.orEmpty(),
            info.series.orEmpty(),
            info.number.orEmpty(),
            info.title,
            // Comics start again with number 1 under the same name.
            info.year?.takeIf { info.format == BookFormat.COMIC }?.toString(),
        ).joinToString("/", prefix = "$libraryId/", transform = ::normalizeName)

    /** The cover of the best file is shown, or else of the first one that has any. */
    private suspend fun saveCover(
        bookId: MetadataId,
        link: MediaLink,
        cover: ByteArray,
    ) {
        val version = "${link.filePath}|${link.sizeBytes}-${link.modifiedAt}"
        val current = dao.findCover(bookId)
        val isBest = dao.findFiles(bookId).firstOrNull()?.first == link.id
        if (current == version || (current != null && !isBest)) return
        val image = coverReader.convert(cover) ?: return
        val isSaved = images.save(bookId, ImageType.POSTER, ProviderImageBytes(image, "image/jpeg"), SOURCE, sourceUrl = null)
        if (isSaved is WorkerOutcome.Success) dao.setCover(bookId, version)
    }
}
