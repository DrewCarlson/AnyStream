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

import java.io.Closeable
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

private const val MAX_ENTRIES = 50_000

/** A page of a comic in a high resolution is far below it. */
private const val MAX_ENTRY_BYTES = 64 * 1024 * 1024

/** The file is not one that can be read, the message tells users why. */
class BookException(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * The files in an EPUB or CBZ, which can come from anywhere: nothing is written to the disk, only entries with a name
 * inside of the archive exist, and no more than [MAX_ENTRY_BYTES] of one are read, whatever it says about its size.
 */
internal class BookArchive private constructor(
    private val zip: ZipFile,
) : Closeable {
    private val entries: Map<String, ZipEntry> = zip
        .entries()
        .asSequence()
        .filterNot(ZipEntry::isDirectory)
        .mapNotNull { entry -> resolve("", entry.name.replace('\\', '/'))?.let { it to entry } }
        .toMap()

    val names: Set<String> get() = entries.keys

    /** Null when there is no such file. */
    fun read(
        name: String,
        maxBytes: Int = MAX_ENTRY_BYTES,
    ): ByteArray? {
        val entry = entries[name] ?: return null
        if (entry.size > maxBytes) throw BookException("$name in the file is too large")
        val bytes = try {
            zip.getInputStream(entry).use { it.readNBytes(maxBytes + 1) }
        } catch (e: ZipException) {
            throw BookException("The file is damaged or encrypted", e)
        }
        if (bytes.size > maxBytes) throw BookException("$name in the file is too large")
        return bytes
    }

    override fun close() = zip.close()

    companion object {
        fun open(file: Path): BookArchive {
            val zip = try {
                ZipFile(file.toFile())
            } catch (_: ZipException) {
                // Old programs write names in another encoding, which only matters for their order.
                try {
                    ZipFile(file.toFile(), Charsets.ISO_8859_1)
                } catch (e: ZipException) {
                    throw BookException("The file is damaged", e)
                }
            }
            try {
                if (zip.size() > MAX_ENTRIES) throw BookException("The archive contains too many files")
                return BookArchive(zip)
            } catch (e: Throwable) {
                zip.close()
                throw e
            }
        }
    }
}

/** The path that [path] in the folder [folder] of an archive refers to, null for one outside of it. */
internal fun resolve(
    folder: String,
    path: String,
): String? {
    if ('\u0000' in path) return null
    val segments = ArrayDeque<String>()
    val start = if (path.startsWith('/')) "" else folder
    "$start/$path".split('/').forEach { segment ->
        when (segment) {
            "", "." -> Unit
            ".." -> segments.removeLastOrNull() ?: return null
            else -> segments += segment
        }
    }
    return segments.joinToString("/").ifEmpty { null }
}
