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
package anystream.media.file

import anystream.disc.discType
import java.nio.file.Path
import kotlin.io.path.name

/**
 * The file whose name tells the title of [this], which is the file itself unless it is the folder of a disc. That one
 * is always called the same, so for "Dune (2021)/Disc 1/BDMV" this is "Dune (2021)/Disc 1/Dune (2021).disc".
 */
internal fun Path.titleFile(): Path {
    val folder = parent
    if (discType == null || folder == null) return this
    val titleFolder = generateSequence(folder) { it.parent }.firstOrNull { it.fileName != null && it.isNamedAfterTitle() } ?: folder
    return resolveSibling("${titleFolder.name}.disc")
}

/** "9 (2009)" isn't the ninth season of a show. */
private fun Path.isNamedAfterTitle(): Boolean = folderLabel(name, season = null) == null || parseReleaseName(name).year != null
