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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.*
import anystream.models.*
import anystream.models.api.Book
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.api.WatchlistItem
import anystream.music.LocalMusicPlayer
import anystream.playerMediaLinkId
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeSection
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.routing.Routes
import anystream.startOver
import anystream.state.PlaybackEndEffect
import anystream.state.WatchStates
import anystream.state.rememberWatchStates
import anystream.util.toAddressQuery
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

@Composable
fun HomeScreen(screenModel: HomeScreenModel) {
    LaunchedEffect(Unit) {
        // It was loaded before another screen was opened.
        (screenModel as? HomeScreenModel.Loaded)?.onRefresh?.invoke()
    }
    when (screenModel) {
        HomeScreenModel.Loading -> HomeLoading()
        HomeScreenModel.Empty -> HomeEmpty()
        is HomeScreenModel.LoadingFailed -> ErrorState("Couldn't load your home screen", onRetry = screenModel.onRetry)
        is HomeScreenModel.Loaded -> HomeContent(screenModel)
    }
}

@Composable
private fun HomeLoading() {
    Div({
        classes("as-home-content")
        attr("role", "status")
        attr("aria-label", "Loading")
    }) {
        HomeHeroSkeleton()
        MediaShelfSkeleton(isWide = true)
        MediaShelfSkeleton()
    }
}

@Composable
private fun HomeContent(model: HomeScreenModel.Loaded) {
    // A refresh that brings nothing new only shows in this flag, and one that failed in the message.
    var loads by remember { mutableStateOf(0) }
    LaunchedEffect(model.isRefreshing) {
        if (!model.isRefreshing && model.message == null) loads++
    }
    val toaster = LocalToaster.current
    LaunchedEffect(model.message) {
        val message = model.message ?: return@LaunchedEffect
        toaster.show(message.removeSuffix("."), ToastLevel.Error, "Check your connection and try again.")
        model.onMessageShown()
    }
    val states = rememberWatchStates(model.userStates, load = loads, onChanged = model.onRefresh)
    val menu = rememberContextMenuState()
    PlaybackEndEffect(model.onRefresh)
    var isScrolled by remember { mutableStateOf(false) }
    Div({
        classes("as-home-content")
        if (isScrolled) classes("is-scrolled")
        onScroll { isScrolled = (it.currentTarget as HTMLElement).scrollTop > 0 }
    }) {
        H1({ classes("visually-hidden") }) { Text("Home") }
        val watching = model.sections.filter(HomeSection::isWatching).flatMap(HomeSection::cards)
        model.featured?.let { card -> HomeHero(card, isContinued = watching.any { it.metadataId == card.metadataId }) }
        if (model.sections.isEmpty()) {
            if (model.rows.any(HomeRow::isHidden)) AllRowsHidden() else HomeEmpty()
        }
        val rows = model.rows.ifEmpty { HomeRowType.entries.map { HomeRow(it.id) } }
        rows.filterNot(HomeRow::isHidden).forEach { row ->
            key(row.id) { HomeRowShelves(row.id, model, states, menu) }
        }
        Movies("Popular movies", model.popular.movies, states, menu, model.libraryUrl(MediaKind.MOVIE))
        Shows("Popular shows", model.popular.tvShows, states, menu, model.libraryUrl(MediaKind.TV))
        menu.Render()
    }
}

/** Of the library with more of [kind], null when there is none. */
private fun HomeScreenModel.Loaded.libraryUrl(
    kind: MediaKind,
    sort: LibrarySort = LibrarySort.TITLE,
): String? = libraries.firstOrNull { it.mediaKind == kind }?.let { "/library/${it.id}${LibraryQuery(sort).toAddressQuery()}" }

@Composable
private fun AllRowsHidden() {
    val router = Router.current
    EmptyState(
        icon = "bi-eye-slash",
        title = "Nothing to show here",
        body = "The rows with something in them are hidden.",
        action = EmptyAction("Choose rows") { router.navigate("/settings/home") },
    )
}

@Composable
private fun HomeRowShelves(
    id: String,
    model: HomeScreenModel.Loaded,
    states: WatchStates,
    menu: ContextMenuState,
) {
    when (id) {
        HomeRowType.CONTINUE_WATCHING.id -> {
            ContinueWatching(model.sections.filter(HomeSection::isWatching).flatMap(HomeSection::cards), states, menu)
        }

        HomeRowType.WATCHLIST.id -> {
            Watchlist(model.watchlist, states, menu) { model.onChange(MediaCardAction.SetInWatchlist(it, false)) }
        }

        HomeRowType.RECENTLY_ADDED_MOVIES.id -> {
            val url = model.libraryUrl(MediaKind.MOVIE, LibrarySort.ADDED)
            Movies("Recently added movies", model.recentlyAdded.movies, states, menu, url)
        }

        HomeRowType.RECENTLY_ADDED_TV.id -> {
            val url = model.libraryUrl(MediaKind.TV, LibrarySort.ADDED)
            Shows("Recently added shows", model.recentlyAdded.tvShows, states, menu, url)
        }

        HomeRowType.RECENTLY_ADDED_MUSIC.id -> {
            val albums = model.sections.flatMap(HomeSection::albums)
            val url = model.libraryUrl(MediaKind.MUSIC, LibrarySort.ADDED)
            MediaShelf("Recently added music", albums, key = { it.id.value }, url) { AlbumCard(it, menu) }
        }

        HomeRowType.CONTINUE_READING.id -> {
            MediaShelf("Continue reading", model.booksOf(id), key = { it.id.value }) { BookCard(it, menu) }
        }

        HomeRowType.RECENTLY_ADDED_BOOKS.id -> {
            val url = model.libraryUrl(MediaKind.BOOK, LibrarySort.ADDED)
            MediaShelf("Recently added books", model.booksOf(id), key = { it.id.value }, url) { BookCard(it, menu) }
        }

        else -> {
            model.discovery.filter { it.id == id }.forEach { row ->
                MediaShelf(row.title, row.items, key = { it.metadataId.toString() }, PinnedRowId.parse(id)?.url) { item ->
                    item.movie?.let { MovieCard(it, item.mediaLinkId, states, menu) }
                    item.tvShow?.let { ShowCard(it, states, menu) }
                }
            }
        }
    }
}

/** Of the page with all of its titles. */
private val PinnedRowId.url: String
    get() = when (type) {
        PinnedRowType.COLLECTION -> "/${Routes.Collection(CollectionId(targetId)).path}"
        PinnedRowType.PLAYLIST -> "/${Routes.Playlist(UserListId(targetId)).path}"
        PinnedRowType.LIBRARY -> "/library/$targetId${LibraryQuery(LibrarySort.ADDED).toAddressQuery()}"
    }

private fun HomeScreenModel.Loaded.booksOf(rowId: String): List<Book> = sections.filter { it.rowId == rowId }.flatMap(HomeSection::books)

/** What was watched last comes first, with the next episodes of shows. */
@Composable
private fun ContinueWatching(
    cards: List<MediaCardModel>,
    states: WatchStates,
    menu: ContextMenuState,
) {
    val router = Router.current
    // Any change of the show or episode forgets the position.
    val items = cards.filter { card -> listOfNotNull(card.metadataId, card.showId).none(states::isChanged) }
    MediaShelf("Continue watching", items, key = { it.metadataId.value }) { card ->
        if (card.isAudiobook) {
            val player = LocalMusicPlayer.current
            PosterCard(
                title = card.title,
                url = "/audiobook/${card.metadataId}",
                images = listOf(CardImage(card.metadataId)),
                menu = menu,
                subtitle = card.progressLine,
                progress = card.state?.progress,
                isWide = true,
                onPlay = { player.continueBook(card.metadataId, onFailure = { router.navigate("/audiobook/${card.metadataId}") }) },
            )
            return@MediaShelf
        }
        val showId = card.showId
        PosterCard(
            title = card.title,
            url = "/media/${card.metadataId}",
            titleUrl = "/media/${showId ?: card.metadataId}",
            images = card.wideImages,
            menu = menu,
            subtitle = card.progressLine,
            progress = card.state?.progress,
            isWide = true,
            onPlay = card.mediaLinkId?.let { { playerMediaLinkId.value = it } },
            menuItems = states.cardMenu(
                id = card.metadataId,
                title = card.subtitle?.takeIf { showId != null } ?: card.title,
                watchingId = showId ?: card.metadataId,
                listName = "Continue watching",
                onStartOver = card.mediaLinkId?.takeIf { card.state?.progress != null }?.let { { startOver(it) } },
                onOpenShow = showId?.let { { router.navigate("/media/$it") } },
            ),
        )
    }
}

/** Like "S1 E2 · 24 min left", or the name of an episode that wasn't started. */
private val MediaCardModel.progressLine: String?
    get() = remainingLabel?.let { remaining ->
        listOfNotNull(subtitle?.substringBefore(" · ")?.takeIf { showId != null }, remaining).joinToString(" · ")
    } ?: subtitle

@Composable
private fun Watchlist(
    items: List<WatchlistItem>,
    states: WatchStates,
    menu: ContextMenuState,
    onRemove: (MetadataId) -> Unit,
) {
    MediaShelf("Watchlist", items, key = { it.metadataId.toString() }) { item ->
        fun removal(id: MetadataId) = listOf(ContextMenuItem.action("Remove from watchlist", icon = "bi-bookmark-x") { onRemove(id) })
        item.movie?.let { MovieCard(it, item.mediaLinkId, states, menu, removal(it.id)) }
        item.tvShow?.let { ShowCard(it, states, menu, removal(it.id)) }
    }
}

@Composable
private fun Movies(
    title: String,
    movies: Map<Movie, MediaLink?>,
    states: WatchStates,
    menu: ContextMenuState,
    url: String?,
) {
    MediaShelf(title, movies.toList(), key = { it.first.id.value }, url) { (movie, link) ->
        MovieCard(movie, link?.id, states, menu)
    }
}

@Composable
private fun MovieCard(
    movie: Movie,
    mediaLinkId: MediaLinkId?,
    states: WatchStates,
    menu: ContextMenuState,
    menuItems: List<ContextMenuItem> = emptyList(),
) {
    PosterCard(
        title = movie.title,
        url = "/media/${movie.id}",
        images = listOf(CardImage(movie.id)),
        menu = menu,
        subtitle = movie.releaseYear,
        state = states[movie.id],
        onPlay = mediaLinkId?.let { { playerMediaLinkId.value = it } },
        menuItems = states.cardMenu(movie.id, movie.title) + menuItems,
    )
}

@Composable
private fun Shows(
    title: String,
    shows: List<TvShow>,
    states: WatchStates,
    menu: ContextMenuState,
    url: String?,
) {
    MediaShelf(title, shows, key = { it.id.value }, url) { show ->
        ShowCard(show, states, menu)
    }
}

@Composable
private fun ShowCard(
    show: TvShow,
    states: WatchStates,
    menu: ContextMenuState,
    menuItems: List<ContextMenuItem> = emptyList(),
) {
    PosterCard(
        title = show.name,
        url = "/media/${show.id}",
        images = listOf(CardImage(show.id)),
        menu = menu,
        subtitle = show.releaseYear,
        state = states[show.id],
        menuItems = states.cardMenu(show.id, show.name) + menuItems,
    )
}

@Composable
private fun HomeEmpty() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val permissions by remember {
        client.user.permissions
    }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())
    EmptyState(
        icon = "bi-folder2-open",
        title = "Nothing to watch yet",
        body = if (canConfigure) {
            "Add a folder with movies, shows, music or books to get started."
        } else {
            "Ask the administrator of your server to add a library."
        },
        action = if (canConfigure) {
            EmptyAction("Add a library", icon = "bi-plus-lg") { router.navigate("/settings/library") }
        } else {
            null
        },
    )
}
