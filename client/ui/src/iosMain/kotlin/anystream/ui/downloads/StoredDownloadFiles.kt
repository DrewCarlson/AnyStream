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
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.usePinned
import platform.Foundation.*

/** Survives restarts and updates, unlike caches, and isn't part of backups. */
internal val downloadDirectory: String by lazy {
    val support = NSSearchPathForDirectoriesInDomains(NSApplicationSupportDirectory, NSUserDomainMask, expandTilde = true).first() as String
    "$support/downloads".also {
        createDirectory(it)
        NSURL.fileURLWithPath(it).setResourceValue(true, forKey = NSURLIsExcludedFromBackupKey, error = null)
    }
}

internal fun createDirectory(path: String): Boolean =
    NSFileManager.defaultManager.createDirectoryAtPath(path, withIntermediateDirectories = true, attributes = null, error = null)

internal fun listDirectory(path: String): List<String> =
    NSFileManager.defaultManager
        .contentsOfDirectoryAtPath(path, error = null)
        .orEmpty()
        .filterIsInstance<String>()

internal class StoredDownloadFiles(
    private val directory: String,
) : DownloadFiles {
    override fun list(directory: String): List<String> = listDirectory("${this.directory}/$directory")

    override fun read(path: String): String? =
        NSString.stringWithContentsOfFile("$directory/$path", encoding = NSUTF8StringEncoding, error = null)

    override fun readBytes(path: String): ByteArray? =
        NSData.dataWithContentsOfFile("$directory/$path")?.run { bytes?.readBytes(length.toInt()) ?: ByteArray(0) }

    @OptIn(BetaInteropApi::class)
    override fun write(
        path: String,
        bytes: ByteArray,
    ) {
        val file = "$directory/$path"
        createDirectory(file.substringBeforeLast('/'))
        val data = when {
            bytes.isEmpty() -> NSData()
            else -> bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
        }
        val isWritten = data.writeToFile(file, atomically = true)
        check(isWritten) { "Failed to write $path" }
    }

    override fun urlOf(path: String): String = checkNotNull(NSURL.fileURLWithPath("$directory/$path").absoluteString)

    override fun delete(path: String) {
        NSFileManager.defaultManager.removeItemAtPath("$directory/$path", error = null)
    }
}
