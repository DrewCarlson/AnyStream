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
package anystream.presentation.music

import androidx.compose.runtime.Stable
import anystream.client.LibrarySelection
import anystream.client.LibrarySelections
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.MusicListensResponse
import anystream.presentation.core.ScreenModel
import anystream.presentation.library.PagedSession
import anystream.presentation.library.Paging

/** What of a library is listed. */
data class MusicSelection(
    val showsArtists: Boolean = false,
    /** For albums. */
    val query: LibraryQuery = LibraryQuery(),
    val isArtistsDescending: Boolean = false,
)

sealed interface MusicLibraryScreenModel : ScreenModel {
    data object Loading : MusicLibraryScreenModel

    data class Loaded(
        val library: Library,
        /** What the user chose. */
        val selection: MusicSelection = MusicSelection(),
        /** What is listed, follows [selection]. */
        val loadedSelection: MusicSelection = selection,
        val onSelectionChange: (MusicSelection) -> Unit = {},
        val albums: List<MusicAlbum> = emptyList(),
        val artists: List<MusicArtist> = emptyList(),
        /** What the user has listened to, null for a list where it isn't shown. */
        val listens: MusicListensResponse? = null,
        /** Including those that aren't loaded yet. */
        val total: Int = albums.size + artists.size,
        val filters: LibraryFilters = LibraryFilters(),
        val paging: Paging = Paging.COMPLETE,
        val onLoadMore: () -> Unit = {},
        /** Where each letter starts, empty when there is no use for it. */
        val letters: Map<String, Int>? = emptyMap(),
        /** Loads everything up to the title at this place. */
        val onJumpTo: (offset: Int) -> Unit = {},
        val isRefreshing: Boolean = false,
        val onRefresh: () -> Unit = {},
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : MusicLibraryScreenModel

    data class LoadingFailed(
        val onRetry: () -> Unit,
    ) : MusicLibraryScreenModel
}

val ALBUM_SORTS = listOf(LibrarySort.TITLE, LibrarySort.ARTIST, LibrarySort.RELEASED, LibrarySort.ADDED)

fun albumCountLabel(count: Int): String = if (count == 1) "1 album" else "$count albums"

fun MusicLibraryScreenModel.Loaded.countLabel(): String =
    when {
        !loadedSelection.showsArtists -> albumCountLabel(total)
        total == 1 -> "1 artist"
        else -> "$total artists"
    }

/** How the user browses music, kept while other screens are open. */
@Stable
class MusicLibrarySession(
    selection: MusicSelection = MusicSelection(),
    onLoaded: (MusicSelection) -> Unit = {},
) : PagedSession<MusicSelection>(selection, onLoaded) {
    internal val listens = MusicListensState()
}

@Stable
class MusicLibrarySessions(
    private val selections: LibrarySelections,
    private val userId: UserId?,
) {
    private val sessions = mutableMapOf<LibraryId, MusicLibrarySession>()

    operator fun get(libraryId: LibraryId): MusicLibrarySession =
        sessions.getOrPut(libraryId) {
            val selection = selections.find(userId, libraryId).run { MusicSelection(showsGroups, query, areGroupsDescending) }
            MusicLibrarySession(selection) {
                selections.save(userId, libraryId, LibrarySelection(it.query, it.showsArtists, it.isArtistsDescending))
            }
        }
}
