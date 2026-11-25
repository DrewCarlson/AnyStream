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
import anystream.models.api.CurrentlyWatching
import anystream.models.api.NextUp
import anystream.models.api.WatchlistItem
import anystream.playerMediaLinkId
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.media.MediaCardAction
import anystream.state.PlaybackEndEffect
import anystream.state.WatchStates
import anystream.state.rememberWatchStates
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import kotlin.time.Duration.Companion.minutes

@Composable
fun HomeScreen(screenModel: HomeScreenModel) {
    LaunchedEffect(Unit) {
        // It was loaded before another screen was opened.
        (screenModel as? HomeScreenModel.Loaded)?.onRefresh?.invoke()
    }
    when (screenModel) {
        HomeScreenModel.Loading -> HomeLoading()
        HomeScreenModel.Empty -> HomeEmpty()
        is HomeScreenModel.LoadingFailed -> HomeLoadFailed(screenModel.onRetry)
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
        MediaShelfSkeleton(isWide = true)
        MediaShelfSkeleton()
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
    Div({ classes("as-home-content") }) {
        H1({ classes("visually-hidden") }) { Text("Home") }
        ContinueWatching(model.currentlyWatching, states, menu)
        NextUp(model.nextUp, states, menu)
        Watchlist(model.watchlist, states, menu) { model.onChange(MediaCardAction.SetInWatchlist(it, false)) }
        Movies("Recently added movies", model.recentlyAdded.movies, states, menu)
        Shows("Recently added TV", model.recentlyAdded.tvShows, states, menu)
        Movies("Popular movies", model.popular.movies, states, menu)
        Shows("Popular TV", model.popular.tvShows, states, menu)
        menu.Render()
    }
}

@Composable
private fun ContinueWatching(
    watching: CurrentlyWatching,
    states: WatchStates,
    menu: ContextMenuState,
) {
    val items = watching.playbackStates.filter { state ->
        val movie = watching.movies[state.id]
        val episode = watching.tvShows[state.id]
        when {
            movie != null -> !states.isChanged(movie.id)

            // Any change of the show or episode forgets the position.
            episode != null -> !states.isChanged(episode.first.id) && !states.isChanged(episode.second.id)

            else -> false
        }
    }
    MediaShelf("Continue watching", items, key = { it.id.value }) { state ->
        val onPlay = { playerMediaLinkId.value = state.mediaLinkId }
        val movie = watching.movies[state.id]
        val episode = watching.tvShows[state.id]
        if (movie != null) {
            PosterCard(
                title = movie.title,
                url = "/media/${movie.id}",
                images = listOf(CardImage(movie.id, ImageType.BACKDROP), CardImage(movie.id)),
                menu = menu,
                subtitle = movie.releaseYear,
                detail = state.timeLeft(),
                progress = state.completedPercent,
                isWide = true,
                onPlay = onPlay,
                menuItems = states.cardMenu(movie.id, movie.title, movie.id, "Continue watching"),
            )
        } else if (episode != null) {
            EpisodeCard(
                show = episode.second,
                episode = episode.first,
                states = states,
                menu = menu,
                listName = "Continue watching",
                detail = state.timeLeft(),
                progress = state.completedPercent,
                onPlay = onPlay,
            )
        }
    }
}

@Composable
private fun NextUp(
    nextUp: List<NextUp>,
    states: WatchStates,
    menu: ContextMenuState,
) {
    val items = nextUp.filter { !states.isChanged(it.upNext.episode.id) && !states.isChanged(it.show.id) }
    MediaShelf("Next up", items, key = { it.show.id.value }) { item ->
        EpisodeCard(
            show = item.show,
            episode = item.upNext.episode,
            states = states,
            menu = menu,
            listName = "Next up",
            onPlay = { playerMediaLinkId.value = item.upNext.mediaLinkId },
        )
    }
}

@Composable
private fun EpisodeCard(
    show: TvShow,
    episode: Episode,
    states: WatchStates,
    menu: ContextMenuState,
    listName: String,
    detail: String? = null,
    progress: Float? = null,
    onPlay: () -> Unit,
) {
    val router = Router.current
    PosterCard(
        title = show.name,
        url = "/media/${episode.id}",
        titleUrl = "/media/${show.id}",
        images = listOf(CardImage(episode.id), CardImage(show.id, ImageType.BACKDROP), CardImage(show.id)),
        menu = menu,
        subtitle = "S${episode.seasonNumber} E${episode.number} · ${episode.name}",
        detail = detail,
        progress = progress,
        isWide = true,
        onPlay = onPlay,
        menuItems = states.cardMenu(episode.id, episode.name, show.id, listName) { router.navigate("/media/${show.id}") },
    )
}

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
) {
    MediaShelf(title, movies.toList(), key = { it.first.id.value }) { (movie, link) ->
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
) {
    MediaShelf(title, shows, key = { it.id.value }) { show ->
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

/** Null for an unknown runtime. */
private fun PlaybackState.timeLeft(): String? {
    if (!runtime.isPositive()) return null
    val left = runtime - position
    return if (left < 1.minutes) "Less than a minute left" else "${left.asFriendlyString()} left"
}

@Composable
private fun HomeEmpty() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val permissions by remember {
        client.user.permissions
    }.collectAsState(client.user.userPermissions())
    val canConfigure = Permission.check(Permission.ConfigureSystem, permissions.orEmpty())

    Div({
        classes("overflow-auto", "w-100")
    }) {
        Div({
            style {
                paddingTop(72.px)
                paddingBottom(40.px)
                paddingLeft(32.px)
                paddingRight(32.px)
            }
        }) {
            EmptyState(
                kind = EmptyStateKind.LIBRARY,
                eyebrow = "Welcome to AnyStream",
                title = "Your home library is empty.",
                body = if (canConfigure) {
                    "Get started by pointing AnyStream at a folder of movies, shows, or music. " +
                        "We'll match titles, fetch artwork, and make everything streamable in seconds."
                } else {
                    "Ask your server administrator to add a library. Once media appears here, " +
                        "you'll see it on your home screen."
                },
                primary = if (canConfigure) {
                    EmptyAction(
                        label = "Add your first library",
                        icon = "bi-plus-lg",
                        onClick = { router.navigate("/settings/library") },
                    )
                } else {
                    null
                },
            )

            if (canConfigure) {
                Div({
                    classes("as-empty-step-grid")
                }) {
                    EmptyStepCard(
                        number = 1,
                        icon = "bi-folder2-open",
                        title = "Add a folder",
                        description = "Point AnyStream at where your media lives.",
                    )
                    EmptyStepCard(
                        number = 2,
                        icon = "bi-arrow-clockwise",
                        title = "Scan & match",
                        description = "We identify titles, fetch art and metadata.",
                    )
                    EmptyStepCard(
                        number = 3,
                        icon = "bi-play",
                        title = "Watch anywhere",
                        description = "Stream to browser, TV, phone — or download.",
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeLoadFailed(onRetry: () -> Unit) {
    Div({
        classes("overflow-auto")
        style {
            paddingTop(72.px)
            paddingBottom(40.px)
            paddingLeft(32.px)
            paddingRight(32.px)
        }
    }) {
        EmptyState(
            kind = EmptyStateKind.LIBRARY,
            title = "We couldn't load your home screen.",
            body = "Check your connection and try again. If the problem persists, your " +
                "server may be temporarily unreachable.",
            primary = EmptyAction(label = "Try again", onClick = onRetry),
        )
    }
}
