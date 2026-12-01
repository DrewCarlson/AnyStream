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
package anystream.music

import anystream.commands.WorkerOutcome
import anystream.db.MusicFileDao
import anystream.di.ServerScope
import anystream.metadata.core.MetadataImageStore
import anystream.metadata.core.api.ProviderId
import anystream.metadata.core.api.ProviderImageBytes
import anystream.models.ImageType
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.file.FileSystem
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.fileSize
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.isRegularFile
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

/** Like a provider, so that the newest picture is shown. */
private val SOURCE = ProviderId("music")
private val COVER_NAMES = listOf("cover", "folder", "front", "album", "albumart")
private val COVER_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

/** Enough for the albums that are read at the same time. */
private const val KNOWN_FOLDERS = 32

/** The covers of albums: an image in their folder, or else the picture inside of one of their files. */
@SingleIn(ServerScope::class)
@Inject
class MusicCovers(
    private val dao: MusicFileDao,
    private val images: MetadataImageStore,
    private val reader: MusicCoverReader,
    private val fs: FileSystem,
) {
    private class Folder(
        val modifiedAt: Long,
        val cover: Path?,
    )

    private val lock = Mutex()
    private val folders = LinkedHashMap<Path, Folder>()

    /** Looks for the cover of an album after its [file] was read. */
    suspend fun update(
        albumId: MetadataId,
        folder: String,
        file: Path?,
    ) {
        val current = dao.findCover(albumId)
        val source = findInFolder(fs.getPath(folder))
            // The pictures of the other files are usually the same.
            ?: file?.takeIf { current == null || current.startsWith("$it|") }
            ?: return
        store(albumId, source, current)
    }

    /** Finds images that were added, changed or removed at or below [path], which no other file tells. */
    suspend fun refresh(path: String) {
        dao
            .findAlbumFolders(path)
            .groupBy({ it.second }, { it.first })
            .forEach { (albumId, albumFolders) ->
                val current = dao.findCover(albumId)
                val source = albumFolders.sorted().firstNotNullOfOrNull { findInFolder(fs.getPath(it)) }
                if (source != null) {
                    store(albumId, source, current)
                } else if (current == null || versionOf(fs.getPath(current.substringBeforeLast('|'))) != current) {
                    dao
                        .findByAlbum(albumId)
                        .filter { it.tags.hasPicture }
                        .minByOrNull { (it.tags.disc ?: 0) * 1_000 + (it.tags.number ?: 0) }
                        ?.let { dao.findPath(it.id) }
                        ?.let { store(albumId, fs.getPath(it), current) }
                }
            }
    }

    private suspend fun store(
        albumId: MetadataId,
        source: Path,
        current: String?,
    ) {
        val version = versionOf(source) ?: return
        // Also when it can't be read, it is only tried again after it was changed.
        if (version == current || !dao.replaceCover(albumId, current, version)) return
        var isDone = false
        try {
            val image = reader.read(source)?.let { ProviderImageBytes(it, "image/jpeg") }
            isDone = image == null ||
                images.save(albumId, ImageType.POSTER, image, SOURCE, sourceUrl = null) is WorkerOutcome.Success
        } finally {
            // Such as when the server stops or the disk is full, the next scan reads it again.
            if (!isDone) withContext(NonCancellable) { dao.replaceCover(albumId, version, current) }
        }
    }

    private suspend fun versionOf(file: Path): String? =
        withContext(IO) {
            try {
                "$file|${file.fileSize()}-${file.getLastModifiedTime().toMillis()}"
            } catch (_: IOException) {
                null
            }
        }

    private suspend fun findInFolder(folder: Path): Path? =
        withContext(IO) {
            val modifiedAt = try {
                folder.getLastModifiedTime().toMillis()
            } catch (_: IOException) {
                return@withContext null
            }
            // Listing a folder with many files again for each of them takes long.
            lock.withLock { folders[folder] }?.takeIf { it.modifiedAt == modifiedAt }?.let { return@withContext it.cover }
            val cover = try {
                folder
                    .listDirectoryEntries()
                    .filter { it.extension.lowercase() in COVER_EXTENSIONS && it.nameWithoutExtension.lowercase() in COVER_NAMES }
                    .filter { it.isRegularFile() }
                    .minByOrNull { COVER_NAMES.indexOf(it.nameWithoutExtension.lowercase()) }
            } catch (_: IOException) {
                return@withContext null
            }
            lock.withLock {
                folders.remove(folder)
                folders[folder] = Folder(modifiedAt, cover)
                if (folders.size > KNOWN_FOLDERS) folders.remove(folders.keys.first())
            }
            cover
        }
}
