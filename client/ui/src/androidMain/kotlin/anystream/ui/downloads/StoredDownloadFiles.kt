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
package anystream.ui.downloads

import anystream.client.downloads.DownloadFiles
import java.io.File
import java.io.IOException

internal class StoredDownloadFiles(
    private val directory: File,
) : DownloadFiles {
    override fun list(directory: String): List<String> =
        this.directory
            .resolve(directory)
            .list()
            .orEmpty()
            .toList()

    override fun read(path: String): String? =
        try {
            directory.resolve(path).readText()
        } catch (_: IOException) {
            null
        }

    override fun readBytes(path: String): ByteArray? =
        try {
            directory.resolve(path).readBytes()
        } catch (_: IOException) {
            null
        }

    override fun write(
        path: String,
        bytes: ByteArray,
    ) {
        val file = directory.resolve(path)
        file.parentFile?.mkdirs()
        // The app can end at any moment.
        val temporary = file.resolveSibling("${file.name}.tmp")
        temporary.outputStream().use {
            it.write(bytes)
            it.fd.sync()
        }
        if (!temporary.renameTo(file)) throw IOException("Failed to write $path")
    }

    override fun urlOf(path: String): String = "file://${directory.resolve(path).toURI().rawPath}"

    override fun delete(path: String) {
        directory.resolve(path).deleteRecursively()
    }
}
