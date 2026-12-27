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
package anystream.acquisition.importing

import anystream.db.AcquisitionDao
import anystream.di.ServerScope
import anystream.models.AcquisitionRow
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.io.IOException
import java.nio.file.Path

/**
 * Tells which files of a library belong to downloads, as clients can save there too. Those can't be moved without taking them
 * away from the client.
 */
@SingleIn(ServerScope::class)
@Inject
class DownloadFiles(
    private val dao: AcquisitionDao,
    private val contents: DownloadContents,
    private val operations: FileOperations,
) {
    /** All files of the download that are still there. */
    suspend fun find(acquisition: AcquisitionRow): List<Path> =
        dao.findFiles(acquisition.id).mapNotNull { contents.find(acquisition, it.sourcePath) }

    suspend fun isOneOf(
        files: List<Path>,
        path: Path,
    ): Boolean = files.any { hasSameName(it, path) && isSameEntry(it, path) }

    /** Whether this or another download has the file itself. Fails when a client can't be asked. */
    suspend fun hasFile(
        acquisition: AcquisitionRow,
        path: Path,
    ): Boolean = isOneOf(find(acquisition), path) || contents.isShared(path)

    private suspend fun isSameEntry(
        first: Path,
        second: Path,
    ): Boolean =
        try {
            operations.isSameEntry(first, second)
        } catch (_: IOException) {
            // One of them is gone.
            false
        }
}
