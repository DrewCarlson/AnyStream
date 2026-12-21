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

import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.music.MusicCoverReader
import anystream.music.convert
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteIfExists
import kotlin.io.path.exists
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.writeBytes

/** The pictures of authors, which have their number at Open Library as their name. */
@SingleIn(ServerScope::class)
@Inject
class BookAuthorImages(
    @param:Named(DATA_PATH) private val dataPath: Path,
    private val coverReader: MusicCoverReader,
) {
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
        return true
    }

    /** Only for ids that are in the database. */
    private fun file(
        authorId: String,
        pictureId: Int,
    ): Path = dataPath.resolve("authors").resolve(authorId).resolve("$pictureId.jpg")
}
