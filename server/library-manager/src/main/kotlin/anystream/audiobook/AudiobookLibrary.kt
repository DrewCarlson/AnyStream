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
package anystream.audiobook

import anystream.db.AudiobookFile
import anystream.db.AudiobookFileDao
import anystream.db.LibraryDao
import anystream.db.MediaLinkDao
import anystream.db.MediaLinkMetadataUpdate
import anystream.db.normalizeName
import anystream.di.ServerScope
import anystream.models.Directory
import anystream.models.MediaLink
import anystream.models.MetadataId
import anystream.music.CoverImages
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
import kotlin.io.path.name

sealed interface AudiobookFileResult {
    data class Added(
        val bookId: MetadataId,
    ) : AudiobookFileResult

    /** The file was renamed or removed while it was read, another job reads it again. */
    data object Outdated : AudiobookFileResult

    data object Unreadable : AudiobookFileResult
}

/** Groups the files of audiobook libraries into books. */
@SingleIn(ServerScope::class)
@Inject
class AudiobookLibrary(
    private val dao: AudiobookFileDao,
    private val mediaLinkDao: MediaLinkDao,
    private val libraryDao: LibraryDao,
    private val reader: AudiobookTagReader,
    private val images: CoverImages,
    private val fs: FileSystem,
) {
    /** Files of one book are read at the same time. */
    private val lock = Mutex()

    /** Read the tags of [link] and link it to its book, which replaces another one that it had before. */
    suspend fun add(link: MediaLink): AudiobookFileResult {
        val path = link.filePath?.let(fs::getPath) ?: return AudiobookFileResult.Unreadable
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return AudiobookFileResult.Outdated
        val tags = reader.read(path, libraryDao.findFolderNames(path, directory)) ?: return AudiobookFileResult.Unreadable
        val bookId = lock.withLock {
            // A part of it would leave a book without files behind.
            withContext(NonCancellable) { place(link, AudiobookFile(link.id, path.toString(), tags)) }
        } ?: return AudiobookFileResult.Outdated
        updateCover(bookId)
        return AudiobookFileResult.Added(bookId)
    }

    /** Read [link] again after an update of the server. It stays with its book, and nothing changes when it can't be read. */
    suspend fun reread(link: MediaLink) {
        val path = link.filePath?.let(fs::getPath) ?: return
        val directory = libraryDao.fetchDirectory(link.directoryId) ?: return
        val tags = reader.read(path, libraryDao.findFolderNames(path, directory)) ?: return
        lock.withLock {
            withContext(NonCancellable) {
                val bookId = mediaLinkDao.findById(link.id)?.takeIf { it.filePath == link.filePath }?.metadataId ?: return@withContext
                dao.save(AudiobookFile(link.id, path.toString(), tags))
                update(bookId)
            }
        }
    }

    /** Describe a book again after more was found out about it. */
    suspend fun refresh(bookId: MetadataId) =
        lock.withLock {
            withContext(NonCancellable) { update(bookId) }
        }

    private suspend fun place(
        link: MediaLink,
        file: AudiobookFile,
    ): MetadataId? {
        val current = mediaLinkDao.findById(link.id)?.takeIf { it.filePath == link.filePath } ?: return null
        val oldId = current.metadataId
        val path = fs.getPath(file.path)
        // The same book in another format is a book of its own, its files would be played one after the other.
        val key = "${folderOf(path)}/${normalizeName(file.tags.title)}/${path.extension.lowercase()}"
        val bookId = dao.findOrCreate(key, file.tags.title)
        if (!mediaLinkDao.updateMetadataIds(MediaLinkMetadataUpdate(link.id, bookId, bookId, filePath = link.filePath))) {
            dao.removeUnused(bookId)
            return null
        }
        dao.save(file)
        update(bookId)
        dao.moveStates(file.id, bookId)
        if (oldId != null && oldId != bookId && !dao.removeUnused(oldId)) update(oldId)
        return bookId
    }

    /** The files can be read in any order, so the names always come from the first one that has them. */
    private suspend fun update(bookId: MetadataId) {
        val files = dao.findByBook(bookId).inOrder()
        if (files.isNotEmpty()) dao.update(bookId, files)
    }

    /** Looks for changed covers at or below [directory], which no other file tells. */
    suspend fun refreshCovers(directory: Directory) = dao.findBooks(directory.filePath).forEach { updateCover(it) }

    private suspend fun updateCover(bookId: MetadataId) {
        val files = dao.findByBook(bookId).inOrder()
        val folder = folderOf(fs.getPath(files.firstOrNull()?.path ?: return))
        val current = dao.findCover(bookId)
        val currentFile = current?.substringBeforeLast('|')
        val image = if (dao.hasOtherBook(folder.toString(), bookId)) null else images.findInFolder(folder)
        val source = image
            ?: files
                .filter { it.tags.hasPicture }
                // The pictures of the other files are usually the same.
                .run { firstOrNull { it.path == currentFile } ?: firstOrNull() }
                ?.let { fs.getPath(it.path) }
            ?: return
        images.store(bookId, source, current) { old, new -> dao.replaceCover(bookId, old, new) }
    }

    private fun folderOf(file: Path): Path {
        var folder = file.parent
        while (isPartFolder(folder.name)) folder = folder.parent ?: break
        return folder
    }
}

/** By their numbers if all files of the book have different ones, or else by their names. */
internal fun List<AudiobookFile>.inOrder(): List<AudiobookFile> {
    val byName = sortedBy { file -> file.path.lowercase().replace(DIGITS) { it.value.trimStart('0').padStart(NUMBER_LENGTH, '0') } }
    val numbers = map { (it.tags.disc ?: 0) to it.tags.number }
    if (numbers.any { (_, number) -> number == null } || numbers.distinct().size < size) return byName
    return byName.sortedWith(compareBy({ it.tags.disc ?: 0 }, { it.tags.number }))
}

private val DIGITS = Regex("\\d+")
private const val NUMBER_LENGTH = 12
