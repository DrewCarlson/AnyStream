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
package anystream.ui.media

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.library.Paging
import anystream.presentation.library.WatchlistScreenModel
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MediaMenu
import anystream.ui.components.MessageBar
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.RefreshBox
import anystream.ui.components.RefreshButton
import anystream.ui.components.ScreenHeader
import anystream.ui.music.LoadingCovers
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.windowSize

@Composable
internal fun WatchlistScreen(
    model: WatchlistScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val loaded = model as? WatchlistScreenModel.Loaded
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = "Watchlist",
            onBackClick = onBackClick,
            subtitle = loaded
                ?.cards
                ?.size
                ?.takeIf { it > 0 }
                ?.let { if (it == 1) "1 title" else "$it titles" },
        ) {
            if (loaded != null) RefreshButton(loaded.isRefreshing, loaded.onRefresh)
        }
        LibraryStateContent(model) { targetState ->
            when (targetState) {
                is WatchlistScreenModel.Loaded -> Titles(targetState, onMediaClick, onPlayMediaClick)
                WatchlistScreenModel.Loading -> LoadingCovers(POSTER_ASPECT_RATIO, windowSize.minGridPosterWidth)
                is WatchlistScreenModel.LoadingFailed -> ErrorState("Couldn't load your watchlist.", targetState.onRetry)
            }
        }
    }
}

@Composable
private fun Titles(
    model: WatchlistScreenModel.Loaded,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
) {
    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
        if (model.cards.isEmpty()) {
            EmptyState(
                message = if (model.isHiddenOnHome) {
                    "Your watchlist is hidden. Show its row on the home screen to see it here."
                } else {
                    "No titles yet. Add movies and shows from their pages."
                },
                icon = Icons.Rounded.BookmarkBorder,
            )
        } else {
            MediaItemGrid(
                cards = model.cards,
                paging = Paging.COMPLETE,
                onLoadMore = {},
                onMediaClick = onMediaClick,
                onPlayMediaClick = onPlayMediaClick,
                onMenuClick = { menuCard = it },
            )
        }
        MessageBar(
            message = model.message,
            onDismiss = model.onMessageShown,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
        )
    }
    MediaMenu(
        card = menuCard,
        onDismiss = { menuCard = null },
        onPlayClick = onPlayMediaClick,
        onMetadataClick = onMediaClick,
        onChange = model.onChange,
    )
}
