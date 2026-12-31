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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardImage
import anystream.components.CardLink
import anystream.components.Chips
import anystream.components.CollectionCard
import anystream.components.ContextMenuItem
import anystream.components.EmptyState
import anystream.components.ErrorState
import anystream.components.IconButton
import anystream.components.LocalToaster
import anystream.components.PosterCard
import anystream.components.PosterGridSkeleton
import anystream.components.PosterImage
import anystream.components.SectionHeader
import anystream.components.activity.BiIcon
import anystream.components.activity.libraryTypeMeta
import anystream.components.cardMenu
import anystream.components.joinGroups
import anystream.components.media.PersonCard
import anystream.components.media.TitleFilesDialog
import anystream.components.media.count
import anystream.components.media.menuItem
import anystream.components.rememberContextMenuState
import anystream.components.searchUrl
import anystream.models.ImageType
import anystream.models.Library
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.SearchResponse
import anystream.music.LocalMusicPlayer
import anystream.music.MusicMenuButton
import anystream.music.queueItems
import anystream.playerMediaLinkId
import anystream.presentation.core.latest
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.manage.produceTitleFiles
import anystream.presentation.music.produceAddToMusicPlaylist
import anystream.state.PlaybackEndEffect
import anystream.state.audiobookStates
import anystream.state.bookStates
import anystream.state.rememberWatchStates
import anystream.util.RecentSearches
import anystream.util.toAddressQuery
import app.softwork.routingcompose.Router
import io.ktor.http.Url
import kotlinx.browser.window
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Ol
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLInputElement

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
    val recentSearches = remember { RecentSearches(client.user.authedUser()?.id) }

    val router = Router.current
    val path by router.getPath("/")

    // The topbar hands its text over as `?q=`, afterwards this screen has its own and keeps the address up to date.
    var addressQuery by remember { mutableStateOf(queryOfAddress()) }
    var query by remember { mutableStateOf(addressQuery) }

    fun keepInAddress(text: String) {
        if (text == addressQuery) return
        addressQuery = text
        router.navigate(searchUrl(text), replace = true)
    }
    LaunchedEffect(path) {
        // Another one comes from a link, like "Search" in the menu, or from going back.
        val asked = queryOfAddress()
        if (asked != addressQuery) {
            addressQuery = asked
            query = asked
        }
    }
    var reload by remember { mutableStateOf(0) }
    val state by produceState<SearchState>(if (query.isBlank()) SearchState.Idle else SearchState.Loading, query.trim(), reload) {
        val text = query.trim()
        if (text.isEmpty()) {
            keepInAddress(text)
            value = SearchState.Idle
            return@produceState
        }
        // The previous results stay until there are new ones.
        if (value !is SearchState.Loaded) value = SearchState.Loading
        delay(SEARCH_DEBOUNCE_MS)
        // Returning from a title and reloading the page show the same results again.
        keepInAddress(text)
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
        H1({ classes("visually-hidden") }) { Text("Search") }
        SearchPageInput(
            value = query,
            onChange = { query = it },
            onSubmit = { if (query.isNotBlank()) recentSearches.add(query.trim()) },
        )
        when (val current = state) {
            SearchState.Idle -> SearchStart(recentSearches) { query = it }

            SearchState.Loading -> SearchLoading()

            SearchState.Failed -> ErrorState("Search failed") { reload++ }

            is SearchState.Loaded -> Div({
                // Whoever opens a result has found something with these words.
                onClick { event ->
                    if ((event.target as? Element)?.closest("a, button") != null) recentSearches.add(current.query)
                }
            }) { SearchResults(current, onRefresh = { reload++ }) }
        }
    }
}

private fun queryOfAddress(): String = runCatching { Url(window.location.href).parameters["q"] }.getOrNull().orEmpty().trim()

/** Before something is typed. */
@Composable
private fun SearchStart(
    recentSearches: RecentSearches,
    onSearch: (String) -> Unit,
) {
    val libraries by LocalAnyStreamClient.current.library.libraries
        .collectAsState()
    if (recentSearches.queries.isNotEmpty()) {
        SectionHeader("Recent searches") {
            Button({
                classes("as-chip-action")
                type(ButtonType.Button)
                attr("aria-label", "Clear recent searches")
                onClick { recentSearches.clear() }
            }) { Text("Clear") }
        }
        Chips("Recent searches") {
            recentSearches.queries.forEach { query ->
                key(query) {
                    Button({
                        classes("as-chip")
                        type(ButtonType.Button)
                        onClick { onSearch(query) }
                    }) {
                        BiIcon("bi-clock-history")
                        Span { Text(query) }
                    }
                }
            }
        }
    }
    if (libraries.isEmpty()) return
    SectionHeader("Browse")
    Div({ classes("as-search-tiles") }) {
        libraries.forEach { library ->
            key(library.id) {
                CardLink("/library/${library.id}", { classes("as-search-tile") }) {
                    BiIcon(libraryTypeMeta(library.mediaKind).icon)
                    Span { Text(library.name) }
                }
            }
        }
    }
    libraries.filter { it.mediaKind == MediaKind.MOVIE || it.mediaKind == MediaKind.TV }.forEach { key(it.id) { LibraryGenres(it) } }
}

@Composable
private fun LibraryGenres(library: Library) {
    val client = LocalAnyStreamClient.current
    // The search works without them.
    val genres = client.library
        .filters(library.id)
        .latest()
        ?.genres
        .orEmpty()
    if (genres.isEmpty()) return
    SectionHeader("${library.name} by genre")
    Chips("${library.name} by genre") {
        genres.forEach { genre ->
            key(genre.id) {
                val query = LibraryQuery(genre = genre.id)
                CardLink("/library/${library.id}${query.toAddressQuery()}", { classes("as-chip") }) { Span { Text(genre.name) } }
            }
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
    val userStates = remember(response) { response.userStates + response.books.bookStates() + response.audiobooks.audiobookStates() }
    val states = rememberWatchStates(userStates, load = state, onChanged = onRefresh)
    val menu = rememberContextMenuState()
    val titles = collectMatches(response)
    val newTitles = rememberNewTitles(state.query, remember(response) { titles.map { it.id }.toSet() })
    if (!response.hasResult()) {
        if (newTitles.isEmpty) {
            EmptyState("bi-search", "No results for \"${state.query}\"", "Check the spelling or try another title.")
        } else {
            P({ classes("as-search-none") }) { Text("Nothing in your library matches \"${state.query}\".") }
        }
        NewTitles(newTitles)
        return
    }
    // A single title would only be there twice.
    if (titles.size > 1) titles.bestMatch(state.query)?.let { TopResultCard(it) }
    listOf("Movies" to true, "Shows" to false).forEach { (title, isMovie) ->
        ResultGrid(title, titles.filter { it.isMovie == isMovie }, { it.id.value }) { entry ->
            PosterCard(
                title = entry.title,
                url = "/media/${entry.id}",
                images = listOf(CardImage(entry.id)),
                menu = menu,
                subtitle = entry.details,
                state = states[entry.id],
                onPlay = response.mediaLink[entry.id]?.takeIf { entry.isMovie }?.let { { playerMediaLinkId.value = it.id } },
                menuItems = states.cardMenu(entry.id, entry.title),
            )
        }
    }
    ResultGrid("Episodes", response.episodes, { it.episode.id.value }, isWide = true) { result ->
        val episode = result.episode
        val show = result.tvShow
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
    ResultGrid("Collections", response.collections, { it.id }) { CollectionCard(it) }
    ResultGrid("Artists", response.music.artists, { it.id.value }) { ArtistCard(it, menu) }
    ResultGrid("Albums", response.music.albums, { it.id.value }) { AlbumCard(it, menu) }
    if (response.music.tracks.isNotEmpty()) {
        val client = LocalAnyStreamClient.current
        val player = LocalMusicPlayer.current
        val toaster = LocalToaster.current
        val adding = produceAddToMusicPlaylist(client)
        val files = produceTitleFiles(client)
        AddToMusicPlaylist(adding)
        TitleFilesDialog(files)
        SectionHeader("Tracks")
        Ol({ classes("as-music-tracks") }) {
            response.music.tracks.forEach { track ->
                key(track.id.value) {
                    TrackRow(
                        track = track,
                        subtitle = "${track.artist} · ${track.album}",
                        options = {
                            MusicMenuButton(track.title, menu) {
                                listOf(
                                    player.queueItems(listOf(track), toaster) + adding.menuItem(track.id),
                                    listOf(
                                        ContextMenuItem.action(
                                            "Go to album",
                                            icon = "bi-disc",
                                        ) { router.navigate("/album/${track.albumId}") },
                                        files.menuItem(ManagedTitle(track.id, MediaType.MUSIC_TRACK, track.title, track.artist)),
                                    ),
                                ).joinGroups()
                            }
                        },
                        onPlay = { player.play(listOf(track)) },
                    )
                }
            }
        }
    }
    ResultGrid("Audiobooks", response.audiobooks, { it.id.value }) { AudiobookCard(it, menu, states = states) }
    ResultGrid("Books", response.books, { it.id.value }) { BookCard(it, menu, states) }
    if (response.people.isNotEmpty()) {
        SectionHeader("People")
        Div({ classes("as-search-people") }) {
            response.people.forEach { person -> key(person.id) { PersonCard(person) } }
        }
    }
    NewTitles(newTitles)
    menu.Render()
}

/** Nothing without [items]. */
@Composable
private fun <T> ResultGrid(
    title: String,
    items: List<T>,
    id: (T) -> Any,
    isWide: Boolean = false,
    card: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) return
    SectionHeader(title)
    Div({
        classes("as-poster-grid")
        if (isWide) classes("wide")
    }) { items.forEach { item -> key(id(item)) { card(item) } } }
}

@Composable
private fun SearchLoading() {
    Div({
        attr("role", "status")
        attr("aria-label", "Searching")
    }) { PosterGridSkeleton() }
}

@Composable
private fun SearchPageInput(
    value: String,
    onChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    var field by remember { mutableStateOf<HTMLInputElement?>(null) }
    Div({ classes("as-search-input") }) {
        BiIcon("bi-search")
        Input(InputType.Text) {
            value(value)
            attr("aria-label", "Search")
            attr("autocomplete", "off")
            attr("enterkeyhint", "search")
            placeholder("Movies, shows, music, books and people")
            ref {
                field = it
                if (value.isEmpty()) it.focus()
                onDispose { field = null }
            }
            onInput { onChange(it.value) }
            onKeyDown { if (it.key == "Enter") onSubmit() }
        }
        if (value.isNotEmpty()) {
            IconButton("bi-x-lg", "Clear search") {
                onChange("")
                field?.focus()
            }
        }
    }
}

@Composable
private fun TopResultCard(entry: MediaEntry) {
    SectionHeader("Best match")
    CardLink("/media/${entry.id}", { classes("as-search-top") }) {
        Div({ classes("as-search-top-poster") }) { PosterImage(listOf(CardImage(entry.id)), "", 300) }
        Div {
            H3 { Text(entry.title) }
            if (entry.details.isNotEmpty()) P { Text(entry.details) }
            if (entry.overview.isNotBlank()) P({ classes("as-search-top-overview") }) { Text(entry.overview) }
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
) {
    /** Like "2004 · 6 seasons". */
    val details: String get() = listOfNotNull(year, subtitle).joinToString(" · ")
}

/** The server has already sorted each kind. */
private fun List<MediaEntry>.bestMatch(query: String): MediaEntry? =
    minByOrNull { entry ->
        when {
            entry.title.equals(query, ignoreCase = true) -> 0
            entry.title.startsWith(query, ignoreCase = true) -> 1
            else -> 2
        }
    }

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
            subtitle = count(result.seasonCount, "season"),
            overview = result.tvShow.overview,
        )
    }
    return movies + shows
}
