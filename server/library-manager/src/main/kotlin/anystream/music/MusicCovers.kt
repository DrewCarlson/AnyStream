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

import anystream.db.MusicFileDao
import anystream.di.ServerScope
import anystream.models.MetadataId
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.nio.file.FileSystem
import java.nio.file.Path

/** The covers of albums: an image in their folder, or else the picture inside of one of their files. */
@SingleIn(ServerScope::class)
@Inject
class MusicCovers(
    private val dao: MusicFileDao,
    private val images: CoverImages,
    private val fs: FileSystem,
) {
    /** Looks for the cover of an album after its [file] was read. */
    suspend fun update(
        albumId: MetadataId,
        folder: String,
        file: Path?,
    ) {
        val current = dao.findCover(albumId)
        val source = images.findInFolder(fs.getPath(folder))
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
                val source = albumFolders.sorted().firstNotNullOfOrNull { images.findInFolder(fs.getPath(it)) }
                if (source != null) {
                    store(albumId, source, current)
                } else if (current == null || images.versionOf(fs.getPath(current.substringBeforeLast('|'))) != current) {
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
    ) = images.store(albumId, source, current) { old, new -> dao.replaceCover(albumId, old, new) }
}
