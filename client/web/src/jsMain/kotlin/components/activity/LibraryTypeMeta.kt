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
package anystream.components.activity

import anystream.models.MediaKind

/**
 * Per-MediaKind icon + accent tone used by folder cards and library
 * headers. Mirrors the design's `LIB_TYPES` table.
 */
data class LibraryTypeMeta(
    val icon: String,
    val tone: String,
)

fun libraryTypeMeta(mediaKind: MediaKind): LibraryTypeMeta =
    when (mediaKind) {
        MediaKind.MOVIE -> LibraryTypeMeta(icon = "bi-film", tone = "#ff3355")
        MediaKind.TV -> LibraryTypeMeta(icon = "bi-tv", tone = "#4db8ff")
        MediaKind.MUSIC -> LibraryTypeMeta(icon = "bi-music-note-beamed", tone = "#a78bfa")
        MediaKind.PHOTO -> LibraryTypeMeta(icon = "bi-images", tone = "#7cf2a0")
        MediaKind.BOOK -> LibraryTypeMeta(icon = "bi-book", tone = "#f27cb4")
        MediaKind.AUDIOBOOK -> LibraryTypeMeta(icon = "bi-headphones", tone = "#ffb347")
        MediaKind.COMIC -> LibraryTypeMeta(icon = "bi-journal-richtext", tone = "#f27cb4")
        MediaKind.GAME -> LibraryTypeMeta(icon = "bi-controller", tone = "#5ec8ff")
        MediaKind.PROGRAM -> LibraryTypeMeta(icon = "bi-window", tone = "#cccccc")
    }
