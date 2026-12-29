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
package anystream.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import anystream.LocalAnyStreamClient
import anystream.components.media.PersonImage
import anystream.models.MetadataId
import anystream.models.api.SearchResponse
import anystream.music.Cover
import anystream.presentation.audiobook.authorNames
import anystream.presentation.collection.sizeLabel
import anystream.routing.Routes
import anystream.screens.canAddTitles
import js.uri.encodeURIComponent
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.*

sealed class SearchDropdownState {
    data object Loading : SearchDropdownState()

    data class Results(
        val response: SearchResponse,
    ) : SearchDropdownState()

    data object Empty : SearchDropdownState()

    data object Failed : SearchDropdownState()
}

/** The page with all results of [query]. */
internal fun searchUrl(query: String): String {
    val text = query.trim()
    return if (text.isEmpty()) "/search" else "/search?q=${encodeURIComponent(text)}"
}

@Composable
fun SearchDropdown(
    state: SearchDropdownState,
    query: String,
    onPick: () -> Unit,
    onRetry: () -> Unit,
) {
    Div({ classes("as-search-dropdown") }) {
        when (state) {
            SearchDropdownState.Loading -> LoadingState()

            SearchDropdownState.Failed -> FailedState(onRetry)

            SearchDropdownState.Empty -> EmptyState(query, onPick)

            is SearchDropdownState.Results -> ResultsState(
                response = state.response,
                query = query,
                onPick = onPick,
            )
        }
    }
}

@Composable
private fun LoadingState() {
    Div({
        attr("role", "status")
        attr("aria-label", "Searching")
    }) {
        repeat(3) { i ->
            Div({ classes("as-search-row") }) {
                Div({ classes("as-search-poster-skel", "as-shimmer") })
                Div({ classes("flex-grow-1") }) {
                    Div({
                        classes("as-shimmer", "as-search-skel-line")
                        style {
                            width((70 - i * 10).percent)
                        }
                    })
                    Div({
                        classes("as-shimmer", "as-search-skel-line", "small")
                        style { width(45.percent) }
                    })
                }
            }
        }
    }
}

@Composable
private fun FailedState(onRetry: () -> Unit) {
    Div({
        classes("as-search-empty")
        attr("role", "alert")
    }) {
        Div({ classes("as-search-empty-title") }) { Text("Search failed") }
        Div({ classes("as-search-empty-body") }) { Text("Check your connection and try again.") }
        Button({
            classes("as-btn-secondary")
            attr("type", "button")
            onClick { onRetry() }
        }) { Text("Try again") }
    }
}

@Composable
private fun EmptyState(
    query: String,
    onPick: () -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val own by client.requests.own.collectAsState()
    val hasNewTitles = canAddTitles() || own?.canRequest == true

    Div({ classes("as-search-empty") }) {
        Div({ classes("as-search-empty-title") }) {
            Text("No results for \"$query\"")
        }
        Div({ classes("as-search-empty-body") }) {
            Text("Check the spelling or try another title.")
        }
    }
    if (hasNewTitles) {
        CardLink(searchUrl(query), { classes("as-search-see-all") }, afterClick = onPick) {
            Text("Search for new titles")
            I({ classes("bi", "bi-arrow-right", "ms-2") })
        }
    }
}

@Composable
private fun ResultsState(
    response: SearchResponse,
    query: String,
    onPick: () -> Unit,
) {
    response.movies.take(6).forEach { movie ->
        ResultRow("/media/${movie.id}", movie.title, "Movie", movie.releaseYear, query, onPick) { ResultPoster(movie.id) }
    }
    response.tvShows.take(6).forEach { result ->
        val show = result.tvShow
        ResultRow("/media/${show.id}", show.name, "Show", show.releaseYear, query, onPick) { ResultPoster(show.id) }
    }
    response.episodes.take(3).forEach { result ->
        val episode = result.episode
        val show = result.tvShow
        val detail = "${show.name} · S${episode.seasonNumber} E${episode.number}"
        ResultRow("/media/${episode.id}", episode.name, "Episode", detail, query, onPick) { ResultPoster(show.id) }
    }
    response.collections.take(3).forEach { collection ->
        val url = "/${Routes.Collection(collection.id).path}"
        ResultRow(url, collection.name, "Collection", collection.sizeLabel, query, onPick) {
            Div({ classes("as-search-collection") }) { PosterCover(collection.posterIds, COLLECTION_ICON) }
        }
    }
    response.music.artists.take(3).forEach { artist ->
        ResultRow("/artist/${artist.id}", artist.name, "Artist", null, query, onPick) { ResultCover(artist.coverId) }
    }
    response.music.albums.take(3).forEach { album ->
        ResultRow("/album/${album.id}", album.title, "Album", album.artist, query, onPick) { ResultCover(album.coverId) }
    }
    response.music.tracks.take(3).forEach { track ->
        ResultRow("/album/${track.albumId}", track.title, "Track", track.artist, query, onPick) { ResultCover(track.coverId) }
    }
    response.audiobooks.take(3).forEach { book ->
        ResultRow("/audiobook/${book.id}", book.title, "Audiobook", book.authorNames, query, onPick) { ResultCover(book.coverId) }
    }
    response.books.take(3).forEach { book ->
        ResultRow("/book/${book.id}", book.title, "Book", book.author, query, onPick) { ResultPoster(book.coverId ?: book.id) }
    }
    response.people.take(3).forEach { person ->
        ResultRow("/person/${person.id}", person.name, "Person", null, query, onPick) {
            Div({ classes("as-search-person") }) { PersonImage(person) }
        }
    }

    CardLink(searchUrl(query), { classes("as-search-see-all") }, afterClick = onPick) {
        Text("See all results for \"${truncate(query, 30)}\"")
        I({ classes("bi", "bi-arrow-right", "ms-2") })
    }
}

@Composable
private fun ResultPoster(id: MetadataId) {
    Img(src = "/api/image/$id/poster.jpg?width=180") {
        classes("as-search-poster")
        attr("loading", "lazy")
    }
}

@Composable
private fun ResultCover(id: MetadataId?) {
    Div({ classes("as-search-person") }) { Cover(id, 180) }
}

@Composable
private fun ResultRow(
    url: String,
    title: String,
    kind: String,
    detail: String?,
    query: String,
    onPick: () -> Unit,
    image: @Composable () -> Unit,
) {
    CardLink(url, { classes("as-search-row", "clickable") }, afterClick = onPick) {
        image()
        Div({
            classes("flex-grow-1")
            style { property("min-width", "0") }
        }) {
            Div({ classes("as-search-row-title") }) {
                HighlightedText(title, query)
            }
            Div({ classes("as-search-row-meta") }) {
                Span { Text(kind) }
                if (detail != null) {
                    Span { Text("·") }
                    Span({ classes("as-search-row-detail") }) { Text(detail) }
                }
            }
        }
    }
}

@Composable
private fun HighlightedText(
    text: String,
    query: String,
) {
    val trimmed = query.trim()
    if (trimmed.isEmpty()) {
        Text(text)
        return
    }
    val idx = text.indexOf(trimmed, ignoreCase = true)
    if (idx < 0) {
        Text(text)
        return
    }
    val before = text.substring(0, idx)
    val match = text.substring(idx, idx + trimmed.length)
    val after = text.substring(idx + trimmed.length)
    if (before.isNotEmpty()) Text(before)
    Span({ classes("as-search-highlight") }) { Text(match) }
    if (after.isNotEmpty()) Text(after)
}

private fun truncate(
    text: String,
    max: Int,
): String {
    return if (text.length > max) text.take(max) + "…" else text
}
