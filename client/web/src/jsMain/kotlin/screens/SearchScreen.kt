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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.*
import anystream.components.media.MediaArtwork
import anystream.components.media.PersonCard
import anystream.models.ImageType
import anystream.models.MetadataId
import anystream.models.api.MusicResults
import anystream.models.api.SearchResponse
import anystream.music.LocalMusicPlayer
import anystream.playerMediaLinkId
import anystream.state.PlaybackEndEffect
import anystream.state.rememberWatchStates
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import js.uri.encodeURIComponent
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.autoFocus
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.*

private const val SEARCH_DEBOUNCE_MS = 320L

private sealed interface SearchState {
    data object Idle : SearchState

    data object Loading : SearchState

    data object Failed : SearchState

    /** Every load is another object. */
    class Loaded(
        val query: String,
        val response: SearchResponse,
    ) : SearchState
}

@Composable
fun SearchScreen() {
    val client = LocalAnyStreamClient.current

    // The topbar hands its text over as `?q=`, afterwards this screen has its own.
    var query by remember {
        mutableStateOf(runCatching { Url(window.location.href).parameters["q"] }.getOrNull().orEmpty())
    }
    var reload by remember { mutableStateOf(0) }
    val state by produceState<SearchState>(if (query.isBlank()) SearchState.Idle else SearchState.Loading, query.trim(), reload) {
        val text = query.trim()
        if (text.isEmpty()) {
            window.history.replaceState(null, "", "/search")
            value = SearchState.Idle
            return@produceState
        }
        // The previous results stay until there are new ones.
        if (value !is SearchState.Loaded) value = SearchState.Loading
        delay(SEARCH_DEBOUNCE_MS)
        // Returning from a title and reloading the page show the same results again.
        window.history.replaceState(null, "", "/search?q=${encodeURIComponent(text)}")
        value = try {
            SearchState.Loaded(text, client.library.search(text))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            (value as? SearchState.Loaded)?.takeIf { it.query == text } ?: SearchState.Failed
        }
    }

    PlaybackEndEffect { reload++ }
    Div({ classes("as-search-page") }) {
        SearchPageInput(
            value = query,
            onChange = { query = it },
            onClear = { query = "" },
        )
        when (val current = state) {
            SearchState.Idle -> SearchHint()
            SearchState.Loading -> SearchLoading()
            SearchState.Failed -> SearchFailed { reload++ }
            is SearchState.Loaded -> SearchResults(current, onRefresh = { reload++ })
        }
    }
}

@Composable
private fun SearchResults(
    state: SearchState.Loaded,
    onRefresh: () -> Unit,
) {
    val response = state.response
    val router = Router.current
    val states = rememberWatchStates(response.userStates, load = state, onChanged = onRefresh)
    val menu = rememberContextMenuState()
    if (!response.hasResult()) {
        NoMatches(query = state.query)
        return
    }
    val titles = collectMatches(response)
    titles.firstOrNull()?.let { TopResultCard(it) }
    if (titles.isNotEmpty()) {
        SectionLabel("In your library (${titles.size})")
        Div({ classes("as-poster-grid") }) {
            titles.forEach { entry ->
                key(entry.id.value) {
                    PosterCard(
                        title = entry.title,
                        url = "/media/${entry.id}",
                        images = listOf(CardImage(entry.id)),
                        menu = menu,
                        subtitle = listOfNotNull(entry.year, entry.subtitle).joinToString(" · "),
                        state = states[entry.id],
                        onPlay = response.mediaLink[entry.id]?.takeIf { entry.isMovie }?.let { { playerMediaLinkId.value = it.id } },
                        menuItems = states.cardMenu(entry.id, entry.title),
                    )
                }
            }
        }
    }
    if (response.episodes.isNotEmpty()) {
        SectionLabel("Episodes (${response.episodes.size})")
        Div({ classes("as-poster-grid", "wide") }) {
            response.episodes.forEach { result ->
                val episode = result.episode
                val show = result.tvShow
                key(episode.id.value) {
                    PosterCard(
                        title = episode.name,
                        url = "/media/${episode.id}",
                        images = listOf(CardImage(episode.id), CardImage(show.id, ImageType.BACKDROP), CardImage(show.id)),
                        menu = menu,
                        subtitle = "${show.name} · S${episode.seasonNumber} E${episode.number}",
                        state = states[episode.id],
                        isWide = true,
                        onPlay = response.mediaLink[episode.id]?.let { { playerMediaLinkId.value = it.id } },
                        menuItems = states.cardMenu(episode.id, episode.name) { router.navigate("/media/${show.id}") },
                    )
                }
            }
        }
    }
    if (response.collections.isNotEmpty()) {
        SectionLabel("Collections (${response.collections.size})")
        Div({ classes("as-poster-grid", "wide") }) {
            response.collections.forEach { collection -> key(collection.id) { CollectionCard(collection) } }
        }
    }
    MusicResults(response.music, menu)
    if (response.audiobooks.isNotEmpty()) {
        SectionLabel("Audiobooks (${response.audiobooks.size})")
        Div({ classes("as-poster-grid") }) { response.audiobooks.forEach { key(it.id.value) { AudiobookCard(it, menu) } } }
    }
    if (response.books.isNotEmpty()) {
        SectionLabel("Books (${response.books.size})")
        Div({ classes("as-poster-grid") }) { response.books.forEach { key(it.id.value) { BookCard(it, menu) } } }
    }
    if (response.people.isNotEmpty()) {
        SectionLabel("People (${response.people.size})")
        Div({ classes("as-search-people") }) {
            response.people.forEach { person -> key(person.id) { PersonCard(person) } }
        }
    }
    menu.Render()
}

@Composable
private fun MusicResults(
    music: MusicResults,
    menu: ContextMenuState,
) {
    if (music.artists.isNotEmpty()) {
        SectionLabel("Artists (${music.artists.size})")
        Div({ classes("as-poster-grid") }) { music.artists.forEach { key(it.id.value) { ArtistCard(it, menu) } } }
    }
    if (music.albums.isNotEmpty()) {
        SectionLabel("Albums (${music.albums.size})")
        Div({ classes("as-poster-grid") }) { music.albums.forEach { key(it.id.value) { AlbumCard(it, menu) } } }
    }
    if (music.tracks.isNotEmpty()) {
        val player = LocalMusicPlayer.current
        SectionLabel("Tracks (${music.tracks.size})")
        Ol({ classes("as-music-tracks") }) {
            music.tracks.forEach { track ->
                key(track.id.value) { TrackRow(track, "${track.artist} · ${track.album}") { player.play(listOf(track)) } }
            }
        }
    }
}

@Composable
private fun SearchHint() {
    P({ classes("as-search-hint") }) { Text("Find movies, shows, episodes, music, books and people by their name.") }
}

@Composable
private fun SearchLoading() {
    Div({
        classes("as-poster-grid")
        attr("role", "status")
        attr("aria-label", "Searching")
    }) { repeat(12) { PosterCardSkeleton() } }
}

@Composable
private fun SearchFailed(onRetry: () -> Unit) {
    Div({
        classes("as-search-no-matches")
        attr("role", "alert")
    }) {
        H2({ classes("as-search-no-matches-title") }) { Text("The search didn't work") }
        P({ classes("as-search-no-matches-body") }) { Text("Check your connection and try again.") }
        Button({
            classes("as-btn-secondary")
            onClick { onRetry() }
        }) { Text("Try again") }
    }
}

@Composable
private fun SearchPageInput(
    value: String,
    onChange: (String) -> Unit,
    onClear: () -> Unit,
) {
    Div({ classes("as-search-input-wrap") }) {
        Div({ classes("as-search-input-inner") }) {
            I({ classes("bi", "bi-search", "as-search-input-icon") })
            Input(InputType.Text) {
                value(value)
                attr("aria-label", "Search")
                placeholder("Search your library…")
                classes("as-search-input-field")
                autoFocus()
                onInput { onChange(it.value) }
            }
            if (value.isNotEmpty()) {
                Button({
                    classes("as-iconbtn")
                    attr("type", "button")
                    attr("aria-label", "Clear search")
                    onClick { onClear() }
                }) { I({ classes("bi", "bi-x-lg") }) }
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    H3({ classes("as-search-section") }) { Text(text) }
}

@Composable
private fun TopResultCard(entry: MediaEntry) {
    SectionLabel("Top result")
    CardLink("/media/${entry.id}", { classes("as-search-top-result") }) {
        Div({ classes("as-search-top-poster") }) { MediaArtwork(entry.id, "poster", "", 240) }
        Div({ classes("flex-grow-1") }) {
            H2({ classes("as-search-top-title") }) { Text(entry.title) }
            Div({ classes("as-search-top-meta") }) {
                Text(
                    listOfNotNull(
                        entry.year,
                        entry.subtitle,
                    ).joinToString(" · "),
                )
            }
            if (entry.overview.isNotBlank()) {
                P({ classes("as-search-top-overview") }) { Text(entry.overview) }
            }
        }
    }
}

@Composable
private fun NoMatches(query: String) {
    Div({ classes("as-search-no-matches") }) {
        H2({ classes("as-search-no-matches-title") }) { Text("No matches in your library") }
        P({ classes("as-search-no-matches-body") }) {
            Text("Nothing is called \"$query\". Check the spelling or try another title.")
        }
    }
}

private data class MediaEntry(
    val id: MetadataId,
    val isMovie: Boolean,
    val title: String,
    val year: String?,
    val subtitle: String?,
    val overview: String,
)

private fun collectMatches(response: SearchResponse): List<MediaEntry> {
    val movies = response.movies.map { movie ->
        MediaEntry(
            id = movie.id,
            isMovie = true,
            title = movie.title,
            year = movie.releaseYear,
            subtitle = null,
            overview = movie.overview,
        )
    }
    val shows = response.tvShows.map { result ->
        MediaEntry(
            id = result.tvShow.id,
            isMovie = false,
            title = result.tvShow.name,
            year = result.tvShow.releaseYear,
            subtitle = "${result.seasonCount} " +
                if (result.seasonCount == 1) "season" else "seasons",
            overview = result.tvShow.overview,
        )
    }
    return movies + shows
}
