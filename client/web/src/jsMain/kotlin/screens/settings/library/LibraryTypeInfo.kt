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

/** How a kind of library is shown. */
data class LibraryTypeInfo(
    val label: String,
    val icon: String,
    val tone: String,
)

fun libraryTypeOf(kind: MediaKind): LibraryTypeInfo =
    when (kind) {
        MediaKind.MOVIE -> LibraryTypeInfo("Movies", "bi-film", "#ff3355")
        MediaKind.TV -> LibraryTypeInfo("Shows", "bi-tv", "#4db8ff")
        MediaKind.MUSIC -> LibraryTypeInfo("Music", "bi-music-note-beamed", "#a78bfa")
        MediaKind.PHOTO -> LibraryTypeInfo("Photos", "bi-images", "#7cf2a0")
        MediaKind.AUDIOBOOK -> LibraryTypeInfo("Audiobooks", "bi-headphones", "#ffb347")
        MediaKind.BOOK -> LibraryTypeInfo("Books and comics", "bi-book", "#f27cb4")
        else -> LibraryTypeInfo("Other", "bi-collection", "#9aa0a6")
    }
