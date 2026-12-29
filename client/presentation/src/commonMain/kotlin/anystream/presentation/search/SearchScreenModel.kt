/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.search

import anystream.models.Genre
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.TagId
import anystream.models.api.SearchResponse
import anystream.presentation.core.ScreenModel
import anystream.presentation.media.MediaCardAction
import anystream.presentation.releases.NewTitlesModel

data class SearchScreenModel(
    val query: String = "",
    val state: State = State.Idle,
    /** True while [state] is not up to date with [query], such as when results are being refined. */
    val isSearching: Boolean = false,
    val onQueryChanged: (String) -> Unit = {},
    /** What was found before with this device, the last one first. */
    val recentSearches: List<String> = emptyList(),
    /** Remembers the [query], when a result is opened or the user finished typing. */
    val onSearchUsed: () -> Unit = {},
    val onClearRecentSearches: () -> Unit = {},
    /** Of movies and shows, whose genres are offered before something is typed. */
    val libraries: List<BrowsedLibrary> = emptyList(),
    val onGenreClicked: (LibraryId, genre: TagId) -> Unit = { _, _ -> },
    val onChange: (MediaCardAction.Change) -> Unit = {},
    /** Something that failed and was undone. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
    /** What isn't in the library but can be requested, below the results. Null when nothing was searched. */
    val newTitles: NewTitlesModel? = null,
    /** Whether a search also finds what isn't in the library, to request it. */
    val findsNewTitles: Boolean = false,
) : ScreenModel {
    /** Whether nothing was found anywhere. */
    val hasNoResults: Boolean get() = state is State.NoResults && newTitles?.isEmpty != false

    sealed interface State {
        /** Nothing to search for. */
        data object Idle : State

        data object Loading : State

        data class Loaded(
            val results: SearchResponse,
            /** What was searched for. */
            val query: String = "",
        ) : State {
            /** Those with results, the one with the closest name is first. */
            val groups: List<SearchGroup> = results
                .toResults()
                .groupBy(SearchResult::type)
                .map { (type, found) -> SearchGroup(type, found) }
                .sortedBy { group -> group.results.minOf { it.name.distanceTo(query) } }

            /** What was most likely searched for, null when no name begins like the [query]. It is also in its group. */
            val bestMatch: SearchResult? = groups
                .firstOrNull()
                ?.results
                ?.minBy { it.name.distanceTo(query) }
                ?.takeIf { it.name.distanceTo(query) < NO_MATCH }
        }

        data class NoResults(
            val query: String,
        ) : State

        data class LoadingFailed(
            val onRetry: () -> Unit,
        ) : State
    }
}

/** @param genres only some, empty until they are loaded. */
data class BrowsedLibrary(
    val library: Library,
    val genres: List<Genre> = emptyList(),
)

private const val NO_MATCH = 3

/** 0 for the same name, up to [NO_MATCH]. */
private fun String.distanceTo(query: String): Int =
    when {
        equals(query, ignoreCase = true) -> 0
        startsWith(query, ignoreCase = true) -> 1
        contains(" $query", ignoreCase = true) -> 2
        else -> NO_MATCH
    }
