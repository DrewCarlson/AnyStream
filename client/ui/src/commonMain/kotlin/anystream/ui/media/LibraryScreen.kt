/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.LibraryFilters
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.countLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.withoutFilters
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.EmptyState
import anystream.ui.components.MediaMenu
import anystream.ui.components.MessageBar
import anystream.ui.components.RefreshBox
import anystream.ui.components.ScreenHeader
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonGrid
import anystream.ui.components.UpdatingBar
import anystream.ui.components.navigationBarHeight

@Composable
fun LibraryScreen(
    model: LibraryScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCollectionsClick: (libraryId: LibraryId) -> Unit = {},
) {
    val loaded = model as? LibraryScreenModel.Loaded
    val filters = loaded?.usableFilters
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(
            title = loaded?.library?.name.orEmpty(),
            onBackClick = onBackClick,
            subtitle = loaded?.run { library.countLabel(total) },
        ) {
            if (loaded != null && filters != null) LibraryActions(loaded, filters) { onCollectionsClick(loaded.library.id) }
        }
        if (loaded != null && filters != null) ActiveFilters(loaded, filters)

        // Updates of the same kind of content must not reset the scroll position.
        AnimatedContent(targetState = model, contentKey = { it::class }) { targetState ->
            when (targetState) {
                is LibraryScreenModel.Loaded -> {
                    LibraryContent(targetState, onMediaClick, onPlayMediaClick)
                }

                LibraryScreenModel.Loading -> {
                    Skeleton { SkeletonGrid() }
                }

                is LibraryScreenModel.LoadingFailed -> {
                    LibraryFailure(targetState.onRetry)
                }

                LibraryScreenModel.NotFound -> {
                    EmptyState(
                        message = "This library doesn't exist anymore.",
                        icon = Icons.Rounded.VideoLibrary,
                        actionLabel = "Go back",
                        onAction = onBackClick,
                    )
                }
            }
        }
    }
}

/** Null when they can't be used, as in an empty library. */
private val LibraryScreenModel.Loaded.usableFilters: LibraryFilters?
    get() = filters.takeIf { cards.isNotEmpty() || loadedQuery.filterCount > 0 || query.filterCount > 0 }

@Composable
private fun LibraryContent(
    model: LibraryScreenModel.Loaded,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
) {
    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    Column {
        UpdatingBar(isUpdating = model.query != model.loadedQuery, label = "Updating titles")
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                model.cards.isNotEmpty() -> MediaItemGrid(
                    cards = model.cards,
                    paging = model.paging,
                    onLoadMore = model.onLoadMore,
                    onMediaClick = onMediaClick,
                    onPlayMediaClick = onPlayMediaClick,
                    onMenuClick = { menuCard = it },
                    selection = model.loadedQuery,
                    letters = model.letters,
                    onJumpTo = model.onJumpTo,
                )

                model.loadedQuery.filterCount > 0 -> NoMatches(onClear = { model.onQueryChange(model.query.withoutFilters()) })

                else -> EmptyLibrary(model.library.mediaKind, model.onRefresh)
            }
            MessageBar(
                message = model.message,
                onDismiss = model.onMessageShown,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
            )
        }
    }
    MediaMenu(
        card = menuCard,
        onDismiss = { menuCard = null },
        onPlayClick = onPlayMediaClick,
        onMetadataClick = onMediaClick,
        onChange = model.onChange,
    )
}
