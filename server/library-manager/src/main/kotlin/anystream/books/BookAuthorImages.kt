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

import anystream.db.BookDetailsDao
import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.metadata.core.findPictureName
import anystream.music.MusicCoverReader
import anystream.music.convert
import anystream.util.RemovedFiles
import anystream.util.StoredFiles
import anystream.util.listFiles
import anystream.util.listFolders
import anystream.util.removeUnusedFiles
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeBytes
import kotlin.time.Instant

private val AUTHOR_ID = Regex("OL\\d+A")
private val TEMPORARY_NAME = Regex("(author)?\\d+\\.tmp")

/** The pictures of authors, which have their number at Open Library as their name. */
@SingleIn(ServerScope::class)
@Inject
class BookAuthorImages(
    @param:Named(DATA_PATH) private val dataPath: Path,
    private val coverReader: MusicCoverReader,
    private val dao: BookDetailsDao,
) {
    private data class PictureKey(
        val authorId: String,
        /** Null for one that wasn't finished. */
        val pictureId: Int?,
    )

    /** A folder must not be deleted while a picture is saved in it. */
    private val fileMutex = Mutex()

    suspend fun find(
        authorId: String,
        pictureId: Int,
    ): Path? = withContext(IO) { file(authorId, pictureId).takeIf(Path::exists) }

    /** Replaces the one that the author had. False when [picture] can't be read. */
    suspend fun save(
        authorId: String,
        pictureId: Int,
        picture: ByteArray,
    ): Boolean {
        val image = coverReader.convert(picture) ?: return false
        fileMutex.withLock {
            withContext(IO) {
                val file = file(authorId, pictureId)
                file.parent.createDirectories()
                val temporary = Files.createTempFile(file.parent, "author", ".tmp")
                try {
                    temporary.writeBytes(image)
                    Files.move(temporary, file, ATOMIC_MOVE, REPLACE_EXISTING)
                    file.parent
                        .listDirectoryEntries()
                        .filter { it != file }
                        .forEach { it.deleteIfExists() }
                } finally {
                    temporary.deleteIfExists()
                }
            }
        }
        return true
    }

    /**
     * Deletes the pictures of authors without a book.
     *
     * @see removeUnusedFiles
     */
    suspend fun removeUnused(
        olderThan: Instant,
        allowsMany: Boolean,
    ): RemovedFiles =
        removeUnusedFiles(findStoredFiles(), olderThan, allowsMany, mutex = { fileMutex }) { keys ->
            dao
                .findUsedPictures(keys.map { it.authorId }.distinct())
                .map { (authorId, pictureId) -> PictureKey(authorId, pictureId) }
                .toSet()
        }

    private fun findStoredFiles(): Sequence<StoredFiles<PictureKey>> =
        dataPath
            .resolve("authors")
            .listFolders()
            .asSequence()
            .filter { AUTHOR_ID.matches(it.name) }
            .flatMap { folder ->
                folder
                    .listFiles()
                    .groupBy { file -> findPictureName(file.name).toIntOrNull().takeIf { file.name.isPictureName() } }
                    .mapValues { (id, files) -> if (id == null) files.filter { TEMPORARY_NAME.matches(it.name) } else files }
                    .filterValues { it.isNotEmpty() }
                    .map { (id, files) -> StoredFiles(PictureKey(folder.name, id), folder, files) }
            }

    private fun String.isPictureName(): Boolean = endsWith(".jpg") || endsWith(".png")

    /** Only for ids that are in the database. */
    private fun file(
        authorId: String,
        pictureId: Int,
    ): Path = dataPath.resolve("authors").resolve(authorId).resolve("$pictureId.jpg")
}
