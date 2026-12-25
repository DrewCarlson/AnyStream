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
package anystream.presentation.library

import androidx.compose.runtime.Immutable
import anystream.models.Library
import anystream.models.MediaKind
import anystream.models.MetadataId
import anystream.presentation.core.ScreenModel
import anystream.routing.Routes

/** The root of the Library tab. */
data class LibrariesScreenModel(
    /** Null until they are known. */
    val libraries: List<LibraryTileModel>? = null,
    val lists: List<LibraryListModel> = emptyList(),
    /** The screen of the library if there is only one, which is shown instead of [libraries]. */
    val onlyLibrary: ScreenModel? = null,
    /** Whether the server didn't tell its libraries. */
    val hasFailed: Boolean = false,
    val isRefreshing: Boolean = false,
    val onRefresh: () -> Unit = {},
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel

@Immutable
data class LibraryTileModel(
    val library: Library,
    /** Null until it is known. */
    val count: Int? = null,
    /** Of what was added last. */
    val coverIds: List<MetadataId> = emptyList(),
) {
    val countLabel: String? get() = count?.let(library::countLabel)
}

/** What users have besides the libraries. */
enum class LibraryList(
    val label: String,
    val route: Routes,
) {
    WATCHLIST("Watchlist", Routes.Watchlist),
    PLAYLISTS("Playlists", Routes.Playlists),
    MUSIC_PLAYLISTS("Music playlists", Routes.MusicPlaylists),
    PODCASTS("Podcasts", Routes.Podcasts),
    DOWNLOADS("Downloads", Routes.Downloads),
    HISTORY("History", Routes.History),
}

data class LibraryListModel(
    val list: LibraryList,
    /** Null when it isn't known without opening the list. */
    val count: Int? = null,
)

/**
 * Only those that make sense with [libraries], which can be empty because they aren't known yet.
 *
 * @param downloadCount null when this platform can't download.
 */
internal fun libraryLists(
    libraries: List<Library>,
    downloadCount: Int?,
): List<LibraryListModel> {
    val kinds = libraries.mapTo(mutableSetOf(), Library::mediaKind)
    val hasVideos = kinds.isEmpty() || MediaKind.MOVIE in kinds || MediaKind.TV in kinds
    return LibraryList.entries.mapNotNull { list ->
        val isUseful = when (list) {
            LibraryList.WATCHLIST, LibraryList.PLAYLISTS, LibraryList.HISTORY -> hasVideos
            LibraryList.MUSIC_PLAYLISTS -> MediaKind.MUSIC in kinds
            LibraryList.PODCASTS -> MediaKind.AUDIOBOOK in kinds
            LibraryList.DOWNLOADS -> downloadCount != null
        }
        if (isUseful) LibraryListModel(list, downloadCount.takeIf { list == LibraryList.DOWNLOADS }) else null
    }
}
