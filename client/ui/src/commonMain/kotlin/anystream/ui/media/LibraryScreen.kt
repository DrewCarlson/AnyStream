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
import anystream.models.Library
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
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.RefreshBox
import anystream.ui.components.RefreshButton
import anystream.ui.components.UpdatingBar
import anystream.ui.music.LoadingCovers
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/**
 * @param onBackClick null for the root of a tab.
 * @param libraries all of them, to switch to another one.
 * @param links other pages to open from here.
 */
@Composable
internal fun LibraryScreen(
    model: LibraryScreenModel,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onCollectionsClick: (libraryId: LibraryId) -> Unit = {},
    libraries: List<Library> = emptyList(),
    onSwitchLibrary: (LibraryId) -> Unit = {},
    links: List<LibraryLink> = emptyList(),
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
) {
    val loaded = model as? LibraryScreenModel.Loaded
    val filters = loaded?.usableFilters
    Column(modifier = modifier.fillMaxSize()) {
        LibraryHeader(
            title = loaded?.library?.name.orEmpty(),
            libraryId = loaded?.library?.id,
            libraries = libraries,
            onSwitchLibrary = onSwitchLibrary,
            onBackClick = onBackClick,
            subtitle = loaded?.run { library.countLabel(total) },
        ) {
            if (loaded != null) RefreshButton(loaded.isRefreshing, loaded.onRefresh)
            if (loaded != null && filters != null) LibraryActions(loaded, filters)
        }
        val collections = loaded?.library?.takeIf { filters?.hasCollections == true }?.let { library ->
            LibraryLink("Collections", Icons.Rounded.VideoLibrary) { onCollectionsClick(library.id) }
        }
        LinkChips(listOfNotNull(collections) + links)
        if (loaded != null && filters != null) {
            ActiveFilters(
                query = loaded.query,
                filters = filters,
                onQueryChange = loaded.onQueryChange,
                hasWatched = true,
                onSave = loaded.onSaveAsCollection,
            )
        }

        LibraryStateContent(model) { targetState ->
            when (targetState) {
                is LibraryScreenModel.Loaded -> {
                    LibraryContent(targetState, onMediaClick, onPlayMediaClick, scrollToTopRequests)
                }

                LibraryScreenModel.Loading -> {
                    LoadingCovers(POSTER_ASPECT_RATIO, windowSize.minGridPosterWidth, hasLetters = true)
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
    scrollToTopRequests: Flow<Unit>,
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
                    scrollToTopRequests = scrollToTopRequests,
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
