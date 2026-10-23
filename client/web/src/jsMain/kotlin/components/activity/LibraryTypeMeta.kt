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

fun libraryTypeMeta(mediaKind: MediaKind): LibraryTypeMeta = when (mediaKind) {
    MediaKind.MOVIE -> LibraryTypeMeta(icon = "bi-film", tone = "#ff3355")
    MediaKind.TV -> LibraryTypeMeta(icon = "bi-tv", tone = "#4db8ff")
    MediaKind.MUSIC -> LibraryTypeMeta(icon = "bi-music-note-beamed", tone = "#a78bfa")
    MediaKind.PHOTO -> LibraryTypeMeta(icon = "bi-images", tone = "#7cf2a0")
    MediaKind.BOOK -> LibraryTypeMeta(icon = "bi-book", tone = "#ffb347")
    MediaKind.AUDIOBOOK -> LibraryTypeMeta(icon = "bi-headphones", tone = "#ffb347")
    MediaKind.COMIC -> LibraryTypeMeta(icon = "bi-journal-richtext", tone = "#f27cb4")
    MediaKind.GAME -> LibraryTypeMeta(icon = "bi-controller", tone = "#5ec8ff")
    MediaKind.PROGRAM -> LibraryTypeMeta(icon = "bi-window", tone = "#cccccc")
}
