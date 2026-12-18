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
import anystream.presentation.media.CardFactory
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel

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
    /** To look around before something is typed. */
    val libraries: List<BrowsedLibrary> = emptyList(),
    val onGenreClicked: (LibraryId, genre: TagId) -> Unit = { _, _ -> },
    val onChange: (MediaCardAction.Change) -> Unit = {},
    /** Something that failed and was undone. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
) : ScreenModel {
    sealed interface State {
        /** Nothing to search for. */
        data object Idle : State

        data object Loading : State

        data class Loaded(
            val results: SearchResponse,
            /** What was searched for. */
            val query: String = "",
        ) : State {
            /** Movies, shows and episodes. */
            val cards: Map<SearchResultType, List<MediaCardModel>> = results.toCards()

            /** Those with results, the one with the best match is first. */
            val types: List<SearchResultType> = SearchResultType.entries
                .map { it to it.names(results) }
                .filter { (_, names) -> names.isNotEmpty() }
                .sortedBy { (_, names) -> names.minOf { it.distanceTo(query) } }
                .map { (type) -> type }
        }

        data class NoResults(
            val query: String,
        ) : State

        data class LoadingFailed(
            val onRetry: () -> Unit,
        ) : State
    }
}

/** @param genres only of movies and shows, empty until they are loaded. */
data class BrowsedLibrary(
    val library: Library,
    val genres: List<Genre> = emptyList(),
)

enum class SearchResultType(
    val title: String,
    internal val names: (SearchResponse) -> List<String>,
) {
    MOVIES("Movies", { results -> results.movies.map { it.title } }),
    SHOWS("Shows", { results -> results.tvShows.map { it.tvShow.name } }),
    EPISODES("Episodes", { results -> results.episodes.map { it.episode.name } }),
    COLLECTIONS("Collections", { results -> results.collections.map { it.name } }),
    ARTISTS("Artists", { results -> results.music.artists.map { it.name } }),
    ALBUMS("Albums", { results -> results.music.albums.map { it.title } }),
    TRACKS("Tracks", { results -> results.music.tracks.map { it.title } }),
    AUDIOBOOKS("Audiobooks", { results -> results.audiobooks.map { it.title } }),
    BOOKS("Books", { results -> results.books.map { it.title } }),
    PEOPLE("People", { results -> results.people.map { it.name } }),
}

private fun String.distanceTo(query: String): Int =
    when {
        equals(query, ignoreCase = true) -> 0
        startsWith(query, ignoreCase = true) -> 1
        else -> 2
    }

private fun SearchResponse.toCards(): Map<SearchResultType, List<MediaCardModel>> {
    val cards = CardFactory(userStates)
    return mapOf(
        SearchResultType.MOVIES to movies.map { movie ->
            cards.movie(movie, mediaLink[movie.id]?.id, listOfNotNull(movie.releaseYear, movie.contentRating).joinToString(" · "))
        },
        SearchResultType.SHOWS to tvShows.map { result ->
            val show = result.tvShow
            val seasonCount = result.seasonCount
            val seasons = if (seasonCount == 1) "1 season" else "$seasonCount seasons"
            cards.show(show, listOfNotNull(show.releaseYear, seasons).joinToString(" · "))
        },
        SearchResultType.EPISODES to episodes.map { cards.episode(it.episode, it.tvShow, mediaLink[it.episode.id]) },
    )
}
