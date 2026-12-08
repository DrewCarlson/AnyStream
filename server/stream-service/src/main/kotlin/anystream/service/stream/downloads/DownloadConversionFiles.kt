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
package anystream.service.stream.downloads

import anystream.di.DATA_PATH
import anystream.di.ServerScope
import anystream.service.stream.OriginalFile
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.Named
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.extension
import kotlin.io.path.fileStore
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.nameWithoutExtension

/** Where the files are that were converted for a download, until the device has them. */
@SingleIn(ServerScope::class)
@Inject
class DownloadConversionFiles(
    @Named(DATA_PATH)
    dataPath: Path,
) {
    private val directory = dataPath.resolve("downloads")
    val workDirectory: Path = directory.resolve("work")

    /** The file of an order, which doesn't have to exist. */
    fun find(id: Int): Path = directory.resolve("$id.mp4")

    /** Null when it doesn't exist. */
    fun open(id: Int): OriginalFile? =
        try {
            OriginalFile(find(id), container = "mp4")
        } catch (_: IOException) {
            null
        }

    /** All that exist, by the id of their order. */
    fun findAll(): Map<Int, Path> {
        if (!directory.exists()) return emptyMap()
        return directory
            .listDirectoryEntries()
            .filter { it.extension == "mp4" }
            .mapNotNull { file -> file.nameWithoutExtension.toIntOrNull()?.to(file) }
            .toMap()
    }

    /** An empty directory for the file that is converted at the moment. */
    fun prepareWork(): Path {
        deleteWork()
        return workDirectory.createDirectories()
    }

    @OptIn(ExperimentalPathApi::class)
    fun deleteWork() = workDirectory.deleteRecursively()

    fun fetchFreeSpace(): Long = directory.createDirectories().fileStore().usableSpace
}
