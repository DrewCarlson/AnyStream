/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.disc

import java.io.IOException
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import kotlin.io.path.extension
import kotlin.io.path.readAttributes

private val DISC_EXTENSIONS = setOf("ifo", "bup", "vob", "m2ts", "mpls", "clpi")
private val BLU_RAY_FOLDERS = listOf("PLAYLIST", "CLIPINF", "STREAM")

/** Changes when the file is replaced, or any file of a disc. */
data class FileVersion(
    val sizeBytes: Long,
    /** In milliseconds since 1970. */
    val modifiedAt: Long,
)

fun BasicFileAttributes.toFileVersion() = FileVersion(size(), lastModifiedTime().toMillis())

/** The version of a file, or of the folder of a disc. */
@Throws(IOException::class)
fun Path.readFileVersion(): FileVersion {
    val attributes = readAttributes<BasicFileAttributes>()
    if (discType == null || !attributes.isDirectory) return attributes.toFileVersion()
    val folders = if (discType == DiscType.DVD) listOf(this) else children().let { BLU_RAY_FOLDERS.mapNotNull(it::get) }
    val versions = folders
        .flatMap { it.listFiles() }
        .filter { it.extension.lowercase() in DISC_EXTENSIONS }
        .map { it.readAttributes<BasicFileAttributes>().toFileVersion() }
    return FileVersion(
        sizeBytes = versions.sumOf(FileVersion::sizeBytes),
        // Other programs like to add files of their own to the folders.
        modifiedAt = versions.maxOfOrNull(FileVersion::modifiedAt) ?: attributes.lastModifiedTime().toMillis(),
    )
}
