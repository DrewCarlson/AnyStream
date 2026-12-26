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
package anystream.media

import anystream.models.MediaKind
import java.nio.file.Path
import kotlin.io.path.extension
import kotlin.io.path.name
import kotlin.io.path.nameWithoutExtension

private val LIKELY_MEDIA = VIDEO_EXTENSIONS + AUDIO_EXTENSIONS + BOOK_EXTENSIONS + setOf(
    // Archives
    "zip",
    "rar",
    "7z",
    "tar",
    "gz",
    "tgz",
    "iso",
    "nrg",
    "mdf",
    // Videos
    "3g2",
    "asf",
    "divx",
    "f4v",
    "flv",
    "ogm",
    "ogv",
    "rm",
    "rmvb",
    "vob",
    "wtv",
    // Audio
    "aa",
    "aax",
    "aaxc",
    "ac3",
    "dff",
    "dsf",
    "dts",
    "eac3",
    "mpc",
    "ra",
    // Books
    "acsm",
    "azw4",
    "cb7",
    "cbt",
    "chm",
    "djvu",
    "fb2",
    "ibooks",
    "kfx",
    "lit",
    "lrf",
    "pdb",
)

/** In other libraries these are booklets and notes. */
private val DOCUMENTS = setOf("doc", "docx", "odt", "pdf", "rtf")

/**
 * The type of a file that a library of [kind] doesn't support, null when nobody expects it to be found there: pictures,
 * subtitles and files for other programs are next to many media files.
 */
internal fun Path.skippedType(kind: MediaKind?): String? {
    if (name.startsWith(".")) return null
    val isTheme = nameWithoutExtension.equals("theme", ignoreCase = true) || parent?.name.equals("theme-music", ignoreCase = true)
    if (isTheme && (kind == MediaKind.MOVIE || kind == MediaKind.TV)) return null
    val type = extension.lowercase()
    val isExpected = when (type) {
        in DOCUMENTS -> kind == MediaKind.BOOK
        else -> type in LIKELY_MEDIA
    }
    return type.takeIf { isExpected }
}
