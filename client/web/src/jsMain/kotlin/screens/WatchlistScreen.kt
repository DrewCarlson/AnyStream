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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.CardImage
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.LocalToaster
import anystream.components.PosterCard
import anystream.components.PosterGridSkeleton
import anystream.components.ToastLevel
import anystream.components.media.count
import anystream.components.rememberContextMenuState
import anystream.playerMediaLinkId
import anystream.presentation.core.LastLoaded
import anystream.presentation.library.WatchlistScreenModel
import anystream.presentation.library.WatchlistScreenPresenter
import anystream.presentation.library.WatchlistScreenProps
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.WatchedChanges
import anystream.state.PlaybackEndEffect
import app.softwork.routingcompose.Router
import kotlinx.coroutines.MainScope
import org.jetbrains.compose.web.dom.Div

private const val TITLE = "Watchlist"

/** What the user wants to watch, the newest first. */
@Composable
fun WatchlistScreen() {
    val client = LocalAnyStreamClient.current
    val presenter = remember(client) { WatchlistScreenPresenter(client) }
    // Leaving the page must not cancel a change.
    val props = remember(client) { WatchlistScreenProps(WatchedChanges(client, MainScope()), LastLoaded()) }
    WatchlistContent(presenter.model(props))
}

@Composable
internal fun WatchlistContent(model: WatchlistScreenModel) {
    when (model) {
        WatchlistScreenModel.Loading -> ListPage(TITLE) { Loading { PosterGridSkeleton() } }
        is WatchlistScreenModel.LoadingFailed -> ListPageError(TITLE, "Couldn't load your watchlist.", onRetry = model.onRetry)
        is WatchlistScreenModel.Loaded -> Watchlist(model)
    }
}

@Composable
private fun Watchlist(model: WatchlistScreenModel.Loaded) {
    val router = Router.current
    val toaster = LocalToaster.current
    val menu = rememberContextMenuState()
    LaunchedEffect(model.message) {
        toaster.show(model.message ?: return@LaunchedEffect, ToastLevel.Error)
        model.onMessageShown()
    }
    PlaybackEndEffect(model.onRefresh)
    ListPage(TITLE, count = count(model.cards.size, "title").takeIf { model.cards.isNotEmpty() }) {
        when {
            model.cards.isNotEmpty() -> {
                Unit
            }

            model.isHiddenOnHome -> {
                EmptyState("bi-bookmark", "Your watchlist can't be shown", "Update the server, or show the watchlist on the home screen.")
            }

            else -> {
                EmptyState(
                    icon = "bi-bookmark",
                    title = "Your watchlist is empty",
                    body = "Add movies and shows from their pages to find them here.",
                    action = EmptyAction("Go to home") { router.navigate("/home") },
                )
            }
        }
        Div({ classes("as-poster-grid") }) {
            model.cards.forEach { card ->
                key(card.metadataId) {
                    PosterCard(
                        title = card.title,
                        url = "/media/${card.metadataId}",
                        images = listOf(CardImage(card.metadataId)),
                        menu = menu,
                        subtitle = card.subtitle ?: "\u00A0",
                        state = card.state,
                        onPlay = card.mediaLinkId?.let { { playerMediaLinkId.value = it } },
                        menuItems = card.actions.toMenu { action ->
                            when (action) {
                                is MediaCardAction.Play -> playerMediaLinkId.value = action.mediaLinkId
                                is MediaCardAction.Open -> router.navigate("/media/${action.metadataId}")
                                is MediaCardAction.Change -> model.onChange(action)
                                is MediaCardAction.EditPlaylist -> Unit
                            }
                        },
                    )
                }
            }
        }
    }
    menu.Render()
}
