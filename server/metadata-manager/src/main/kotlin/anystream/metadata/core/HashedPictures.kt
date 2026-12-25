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
package anystream.metadata.core

import anystream.util.listFiles
import java.nio.file.Path
import kotlin.io.path.name

private val HASH = Regex("[0-9a-f]{64}")
private val TEMPORARY_NAME = Regex("[0-9a-f]{64}\\d+\\.tmp")
private val EXTENSIONS = setOf("jpg", "png", "webp", "gif", "avif", "bin")

/** The pictures in this folder with a hash as their name, together with their smaller versions. Unfinished ones have an empty hash. */
internal fun Path.findPicturesByHash(): Map<String, List<Path>> =
    listFiles()
        .mapNotNull { file -> findHash(file.name)?.let { it to file } }
        .groupBy({ (hash) -> hash }, { (_, file) -> file })

private fun findHash(fileName: String): String? =
    when {
        TEMPORARY_NAME.matches(fileName) -> ""
        fileName.substringAfterLast('.') in EXTENSIONS -> findPictureName(fileName).takeIf { HASH.matches(it) }
        else -> null
    }
