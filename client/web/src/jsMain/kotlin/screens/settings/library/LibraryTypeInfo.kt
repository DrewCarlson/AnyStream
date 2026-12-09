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
package anystream.screens.settings.library

import anystream.models.MediaKind

/**
 * UI metadata for each library kind: label, Bootstrap icon, accent color, and whether
 * the server currently supports scanning this kind.
 */
data class LibraryTypeInfo(
    val kind: MediaKind,
    val label: String,
    val icon: String,
    val tone: String,
    val supported: Boolean,
)

val LIBRARY_TYPES: List<LibraryTypeInfo> = listOf(
    LibraryTypeInfo(MediaKind.MOVIE, "Movies", "bi-film", "#ff3355", supported = true),
    LibraryTypeInfo(MediaKind.TV, "TV Shows", "bi-tv", "#4db8ff", supported = true),
    LibraryTypeInfo(MediaKind.MUSIC, "Music", "bi-music-note-beamed", "#a78bfa", supported = true),
    LibraryTypeInfo(MediaKind.PHOTO, "Photos", "bi-images", "#7cf2a0", supported = false),
    LibraryTypeInfo(MediaKind.AUDIOBOOK, "Audiobooks", "bi-headphones", "#ffb347", supported = true),
    LibraryTypeInfo(MediaKind.COMIC, "Comics", "bi-file-earmark-image", "#f27cb4", supported = false),
    LibraryTypeInfo(MediaKind.BOOK, "Books", "bi-book", "#f27cb4", supported = false),
    LibraryTypeInfo(MediaKind.PROGRAM, "Software", "bi-window", "#f27cb4", supported = false),
    LibraryTypeInfo(MediaKind.GAME, "Games", "bi-controller", "#f27cb4", supported = false),
)

fun libraryTypeOf(kind: MediaKind): LibraryTypeInfo {
    return LIBRARY_TYPES.firstOrNull { it.kind == kind }
        ?: LibraryTypeInfo(kind, kind.name, "bi-question-lg", "#9aa0a6", supported = false)
}
