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
import anystream.models.api.HomeRow
import anystream.models.api.HomeRowType
import anystream.models.api.PinnedRowId
import anystream.models.api.PinnedRowType
import anystream.models.api.WatchlistItem
import anystream.music.LocalMusicPlayer
import anystream.playerMediaLinkId
import anystream.presentation.home.HomeItem
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.home.HomeSection
import anystream.presentation.home.withDefaults
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.routing.Routes
import anystream.screens.settings.settingsAddress
import anystream.startOver
import anystream.state.PlaybackEndEffect
import anystream.state.WatchStates
import anystream.state.bookStates
import anystream.state.rememberWatchStates
import anystream.util.toAddressQuery
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

@Composable
fun HomeScreen(screenModel: HomeScreenModel) {
    LaunchedEffect(Unit) {
        // It was loaded before another screen was opened.
        (screenModel as? HomeScreenModel.Loaded)?.takeUnless { it.isStored }?.onRefresh?.invoke()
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
    val userStates = remember(model.userStates, model.sections) {
        val audiobooks = model.sections.flatMap(HomeSection::cards).filter(MediaCardModel::isAudiobook)
        model.userStates + model.sections.flatMap(HomeSection::books).bookStates() +
            audiobooks.associate { it.metadataId to (it.state ?: UserMediaState()) }
    }
    val states = rememberWatchStates(userStates, load = loads, onChanged = model.onRefresh)
    val menu = rememberContextMenuState()
    val router = Router.current
    PlaybackEndEffect(model.onRefresh)
    DisposableEffect(Unit) { onDispose { fadeTopbar(scrollTop = 0.0) } }
    Div({
        classes("as-home-content")
        onScroll { fadeTopbar((it.currentTarget as HTMLElement).scrollTop) }
    }) {
        H1({ classes("visually-hidden") }) { Text("Home") }
        val continued = model.sections.filter(HomeSection::isWatching).flatMap(HomeSection::cards)
        // Any change of the show or episode forgets the position.
        val watching = continued.filter { card -> listOfNotNull(card.metadataId, card.showId).none(states::isChanged) }
        val isContinued = continued.any { it.metadataId == model.featured?.metadataId }
        val featured = if (isContinued) watching.firstOrNull() else model.featured
        if (featured != null) {
            val items = if (isContinued) states.watchingMenu(featured, router) else states.cardMenu(featured.metadataId, featured.title)
            HomeHero(featured, isContinued, menu, items)
        }
        if (model.sections.isEmpty()) {
            if (model.rows.any(HomeRow::isHidden)) AllRowsHidden() else HomeEmpty()
        }
        val rows = remember(model.rows) {
            model.rows
                .ifEmpty { HomeRowType.entries.map { HomeRow(it.id) } }
                .withDefaults()
        }
        // The top of the page shows it already.
        val watchingRow = watching.takeUnless { featured != null && it.singleOrNull()?.metadataId == featured.metadataId }.orEmpty()
        rows.filterNot(HomeRow::isHidden).forEach { row ->
            key(row.id) { HomeRowShelves(row.id, model, watchingRow, states, menu) }
        }
        menu.Render()
    }
}

@Composable
private fun AllRowsHidden() {
    val router = Router.current
    EmptyState(
        icon = "bi-eye-slash",
        title = "Nothing to show here",
        body = "All rows with content are hidden.",
        action = EmptyAction("Choose rows") { router.navigate(settingsAddress("home")) },
    )
}

@Composable
private fun HomeRowShelves(
    id: String,
    model: HomeScreenModel.Loaded,
    watching: List<MediaCardModel>,
    states: WatchStates,
    menu: ContextMenuState,
) {
    when (id) {
        HomeRowType.CONTINUE_WATCHING.id -> {
            ContinueWatching(watching, states, menu)
        }

        HomeRowType.WATCHLIST.id -> {
            Watchlist(model.watchlist, states, menu) { model.onChange(MediaCardAction.SetInWatchlist(it, false)) }
        }

        HomeRowType.RECENTLY_ADDED_MOVIES.id,
        HomeRowType.RECENTLY_ADDED_TV.id,
        HomeRowType.RECENTLY_ADDED_MUSIC.id,
        HomeRowType.RECENTLY_ADDED_AUDIOBOOKS.id,
        HomeRowType.RECENTLY_ADDED_BOOKS.id,
        -> {
            val section = model.sections.firstOrNull { it.rowId == id } ?: return
            val movies = model.recentlyAdded.movies.entries
                .associateBy { (movie, _) -> movie.id }
            val shows = model.recentlyAdded.tvShows.associateBy(TvShow::id)
            val url = section.library?.let { "/library/${it.id}${LibraryQuery(LibrarySort.ADDED).toAddressQuery()}" }
            MediaShelf(section.title, section.items, key = { it.id.value }, url) { item ->
                when (item) {
                    is HomeItem.Title -> {
                        movies[item.id]?.let { (movie, link) -> MovieCard(movie, link?.id, states, menu) }
                        shows[item.id]?.let { ShowCard(it, states, menu) }
                        if (item.card.isAudiobook) NewAudiobookCard(item.card, menu)
                    }

                    is HomeItem.Album -> {
                        AlbumCard(item.album, menu)
                    }

                    is HomeItem.Read -> {
                        BookCard(item.book, menu, states)
                    }
                }
            }
        }

        HomeRowType.CONTINUE_LISTENING.id -> {
            val section = model.sections.firstOrNull { it.rowId == id } ?: return
            MediaShelf(section.title, section.albums, key = { it.id.value }) { AlbumCard(it, menu) }
        }

        HomeRowType.CONTINUE_READING.id -> {
            val section = model.sections.firstOrNull { it.rowId == id } ?: return
            ContinueReading(section, states, menu)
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

/** What was watched last comes first, with the next episodes of shows. */
@Composable
private fun ContinueWatching(
    cards: List<MediaCardModel>,
    states: WatchStates,
    menu: ContextMenuState,
) {
    val router = Router.current
    MediaShelf("Continue watching", cards, key = { it.metadataId.value }) { card ->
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
            menuItems = states.watchingMenu(card, router),
        )
    }
}

/** Books and audiobooks, what was used last comes first. */
@Composable
private fun ContinueReading(
    section: HomeSection,
    states: WatchStates,
    menu: ContextMenuState,
) {
    val router = Router.current
    val player = LocalMusicPlayer.current
    // Any change of an audiobook forgets the position.
    val items = section.items.filterNot { it is HomeItem.Title && states.isChanged(it.id) }
    MediaShelf(section.title, items, key = { it.id.value }) { item ->
        when (item) {
            is HomeItem.Title -> {
                val card = item.card
                val url = "/audiobook/${card.metadataId}"
                PosterCard(
                    title = card.title,
                    url = url,
                    images = listOf(CardImage(card.metadataId)),
                    menu = menu,
                    subtitle = card.progressLine,
                    progress = card.state?.progress,
                    isSquare = true,
                    onPlay = { player.continueBook(card.metadataId, onFailure = { router.navigate(url) }) },
                    menuItems = states.audiobookMenu(card.metadataId, card.title),
                )
            }

            is HomeItem.Read -> {
                BookCard(item.book, menu, states)
            }

            is HomeItem.Album -> {
                AlbumCard(item.album, menu)
            }
        }
    }
}

/** What can be done with something that is continued. */
private fun WatchStates.watchingMenu(
    card: MediaCardModel,
    router: Router,
): List<ContextMenuItem> {
    val showId = card.showId
    return cardMenu(
        id = card.metadataId,
        title = card.subtitle?.takeIf { showId != null } ?: card.title,
        watchingId = showId ?: card.metadataId,
        listName = "Continue watching",
        onStartOver = card.mediaLinkId?.takeIf { card.state?.progress != null }?.let { { startOver(it) } },
        onOpenShow = showId?.let { { router.navigate("/media/$it") } },
    )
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
private fun NewAudiobookCard(
    card: MediaCardModel,
    menu: ContextMenuState,
) {
    PosterCard(
        title = card.title,
        url = "/audiobook/${card.metadataId}",
        images = listOf(CardImage(card.metadataId)),
        menu = menu,
        subtitle = card.subtitle,
        state = card.state,
        isSquare = true,
    )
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
            "Ask your server administrator to add a library."
        },
        action = if (canConfigure) {
            EmptyAction("Add a library", icon = "bi-plus-lg") { router.navigate(settingsAddress("libraries")) }
        } else {
            null
        },
    )
}
