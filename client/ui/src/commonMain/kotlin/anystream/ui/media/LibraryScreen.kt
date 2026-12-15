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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.library.LibraryScreenModel
import anystream.presentation.library.countLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.withoutFilters
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.MediaMenu
import anystream.ui.components.MessageBar
import anystream.ui.components.RefreshBox
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.home.LibraryOptions

@Composable
fun LibraryScreen(
    model: LibraryScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onCollectionsClick: (libraryId: LibraryId) -> Unit = {},
) {
    Column(modifier = modifier.fillMaxSize()) {
        ScreenHeader(
            title = (model as? LibraryScreenModel.Loaded)?.library?.name.orEmpty(),
            onBackClick = onBackClick,
        ) {
            if (model is LibraryScreenModel.Loaded) {
                Text(
                    text = model.library.countLabel(model.total),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SecondaryLabelColor,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(horizontal = 16.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                model.homePin?.let { LibraryOptions(it) }
            }
        }

        // Updates of the same kind of content must not reset the scroll position.
        AnimatedContent(targetState = model, contentKey = { it::class }) { targetState ->
            when (targetState) {
                is LibraryScreenModel.Loaded -> {
                    LibraryContent(targetState, onMediaClick, onPlayMediaClick, onCollectionsClick)
                }

                LibraryScreenModel.Loading -> {
                    StatusScreen()
                }

                is LibraryScreenModel.LoadingFailed -> {
                    StatusScreen(
                        message = "Couldn't load this library.",
                        onRetry = targetState.onRetry,
                    )
                }

                LibraryScreenModel.NotFound -> {
                    StatusScreen(message = "Library not found.")
                }
            }
        }
    }
}

@Composable
private fun LibraryContent(
    model: LibraryScreenModel.Loaded,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onCollectionsClick: (libraryId: LibraryId) -> Unit,
) {
    var menuCard by remember { mutableStateOf<MediaCardModel?>(null) }
    val isFiltered = model.loadedQuery.filterCount > 0
    Column {
        model.filters
            ?.takeIf { isFiltered || model.query.filterCount > 0 || model.cards.isNotEmpty() }
            ?.let { LibraryControls(model, it, onCollectionsClick = { onCollectionsClick(model.library.id) }) }
        Box(modifier = Modifier.fillMaxWidth().height(2.dp)) {
            if (model.query != model.loadedQuery) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics { contentDescription = "Updating titles" },
                )
            }
        }
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                model.cards.isNotEmpty() -> LetterGrid(
                    selection = model.loadedQuery,
                    letters = model.letters,
                    onJumpTo = model.onJumpTo,
                    itemCount = model.cards.size,
                    paging = model.paging,
                ) { gridState, gridModifier ->
                    MediaItemGrid(
                        cards = model.cards,
                        paging = model.paging,
                        onLoadMore = model.onLoadMore,
                        onMediaClick = onMediaClick,
                        onPlayMediaClick = onPlayMediaClick,
                        onMenuClick = { menuCard = it },
                        modifier = gridModifier,
                        gridState = gridState,
                    )
                }

                isFiltered -> StatusScreen(
                    message = "Nothing matches these filters.",
                    actionLabel = "Clear filters",
                    onRetry = { model.onQueryChange(model.query.withoutFilters()) },
                )

                else -> StatusScreen(message = "This library is empty.")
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
