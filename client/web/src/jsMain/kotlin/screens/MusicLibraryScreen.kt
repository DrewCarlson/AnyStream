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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.LibrarySelection
import anystream.components.LibraryControls
import anystream.components.LinkedText
import anystream.components.WithLetters
import anystream.components.media.MediaIcon
import anystream.components.rememberContextMenuState
import anystream.models.Library
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.MediaKind
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.models.api.Notification
import anystream.music.ListenShelves
import anystream.presentation.music.MusicListensState
import anystream.presentation.music.albumCountLabel
import anystream.routing.Routes
import anystream.state.LibraryPage
import anystream.state.LibraryTitles
import anystream.state.keepSelection
import anystream.state.rememberLibraryAddress
import anystream.util.ARTISTS
import anystream.util.isFiltered
import anystream.util.parseLibraryQuery
import anystream.util.showsArtists
import anystream.util.toAddressQuery
import anystream.util.withoutFilters
import app.softwork.routingcompose.Router
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.dom.*

private const val REFETCH_DEBOUNCE_MS = 500L

private data class MusicKey(
    val userId: UserId?,
    val library: Library,
    val query: LibraryQuery,
    val showsArtists: Boolean,
)

private class MusicTitles(
    val albums: LibraryTitles<MusicAlbum>?,
    val artists: LibraryTitles<MusicArtist>?,
    val listens: MusicListensState,
) {
    val shown: LibraryTitles<*> get() = checkNotNull(albums ?: artists)
}

/** Returning from an album continues at the same place. */
private var lastTitles: Pair<MusicKey, MusicTitles>? = null

@Composable
internal fun MusicLibraryScreen(library: Library) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val address = rememberLibraryAddress(library.id, ARTISTS)
    val query = remember(address) { parseLibraryQuery(address).copy(contentRating = null, watched = null) }
    val showsArtists = showsArtists(address)
    val titlesKey = MusicKey(client.user.authedUser()?.id, library, query, showsArtists)
    val titles = remember(titlesKey) {
        lastTitles?.takeIf { it.first == titlesKey }?.second ?: MusicTitles(
            albums = LibraryTitles { offset, limit ->
                client.music.getAlbums(library.id, offset, limit, query).run { LibraryPage(albums, offset, total) }
            }.takeIf { !showsArtists },
            artists = LibraryTitles { offset, limit ->
                client.music.getArtists(library.id, offset, limit, query.descending == true).run { LibraryPage(artists, offset, total) }
            }.takeIf { showsArtists },
            listens = lastTitles
                ?.takeIf { (key) -> key.userId == titlesKey.userId && key.library.id == library.id }
                ?.second
                ?.listens ?: MusicListensState(),
        ).also { lastTitles = titlesKey to it }
    }
    val shown = titles.shown
    val scope = rememberCoroutineScope()
    val refresh: () -> Unit = { scope.launch { shown.refresh() } }
    LaunchedEffect(titles) {
        launch { shown.refresh() }
        launch { titles.listens.refresh(client, library.id) }
        client.notifications.notifications
            .filter { (it is Notification.MediaChanged && it.libraryId == library.id) || it is Notification.SessionReady }
            .debounce(REFETCH_DEBOUNCE_MS)
            .collect {
                launch { titles.listens.refresh(client, library.id) }
                shown.refresh()
            }
    }
    val filters by produceState(LibraryFilters(), library.id) {
        value = runCatching { client.library.getLibraryFilters(library.id) }.getOrDefault(value)
    }

    fun setQuery(newQuery: LibraryQuery) {
        client.keepSelection(library.id, LibrarySelection(newQuery))
        router.navigate("/library/${library.id}${newQuery.toAddressQuery()}", replace = true)
    }

    val total = shown.total
    if (total == 0 && !query.isFiltered) return LibraryEmpty(library)
    Div({ classes("as-library") }) {
        Div({ classes("as-library-header") }) {
            Div({ classes("as-library-title-row") }) {
                H1 { Text(library.name) }
                Span({
                    classes("as-library-count")
                    attr("role", "status")
                }) { Text(total?.let { countLabel(it, showsArtists) }.orEmpty()) }
                LinkedText("/${Routes.MusicPlaylists.path}", attrs = { classes("as-library-link") }) {
                    MediaIcon("music-note-list")
                    Text(" Playlists")
                }
            }
            Div({
                classes("as-library-views")
                attr("role", "group")
                attr("aria-label", "Show")
            }) {
                ViewButton("Albums", isSelected = !showsArtists) { setQuery(LibraryQuery()) }
                ViewButton("Artists", isSelected = showsArtists) {
                    client.keepSelection(library.id, LibrarySelection(showsGroups = true))
                    router.navigate("/library/${library.id}?view=$ARTISTS", replace = true)
                }
            }
            if (!showsArtists) LibraryControls(MediaKind.MUSIC, query, filters, ::setQuery)
        }
        val menu = rememberContextMenuState()
        when {
            total == null && shown.hasFailed -> LoadFailed("Couldn't load this library.", refresh)

            total == 0 -> NoMatches { setQuery(query.withoutFilters()) }

            else -> key(titles) {
                WithLetters(library.id, query.takeIf { !showsArtists }, shown) {
                    val listens: @Composable () -> Unit = { ListenShelves(titles.listens.content, menu) }
                    titles.albums?.let { albums ->
                        CardGrid(albums, menu, isSquare = true, header = if (query.isFiltered) null else listens) { AlbumCard(it, menu) }
                    }
                    titles.artists?.let { artists -> CardGrid(artists, menu, isSquare = true) { ArtistCard(it, menu) } }
                }
            }
        }
        if (total != null && shown.hasFailed) LoadFailed("Some titles couldn't be loaded.", refresh)
    }
}

private fun countLabel(
    count: Int,
    showsArtists: Boolean,
): String =
    when {
        !showsArtists -> albumCountLabel(count)
        count == 1 -> "1 artist"
        else -> "$count artists"
    }

@Composable
internal fun ViewButton(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes(if (isSelected) "as-btn-primary" else "as-btn-secondary")
        attr("type", "button")
        attr("aria-pressed", isSelected.toString())
        onClick { onClick() }
    }) { Text(label) }
}
