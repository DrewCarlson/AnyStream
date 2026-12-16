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
package anystream.ui.music

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.LibraryQuery
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.library.directionLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.isDescending
import anystream.presentation.library.label
import anystream.presentation.library.withoutFilters
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.countLabel
import anystream.ui.components.BottomSheet
import anystream.ui.components.MessageBar
import anystream.ui.components.RefreshBox
import anystream.ui.components.ScreenHeader
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.components.StatusScreen
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.ChoiceChip

@Composable
internal fun MusicLibraryScreen(
    model: MusicLibraryScreenModel,
    onAlbumClick: (MetadataId) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    onPlaylistsClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit = { _, _ -> },
) {
    Column(modifier.fillMaxSize()) {
        ScreenHeader(
            title = (model as? MusicLibraryScreenModel.Loaded)?.library?.name.orEmpty(),
            onBackClick = onBackClick,
        ) {
            if (model is MusicLibraryScreenModel.Loaded) {
                Text(
                    text = model.countLabel(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = SecondaryLabelColor,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 16.dp).semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        // Updates of the same kind of content must not reset the scroll position.
        AnimatedContent(targetState = model, contentKey = { it::class }) { targetState ->
            when (targetState) {
                is MusicLibraryScreenModel.Loaded -> MusicLibrary(targetState, onAlbumClick, onArtistClick, onPlaylistsClick, onPlay)

                MusicLibraryScreenModel.Loading -> StatusScreen()

                is MusicLibraryScreenModel.LoadingFailed -> StatusScreen(
                    message = "Couldn't load this library.",
                    onRetry = targetState.onRetry,
                )
            }
        }
    }
}

@Composable
private fun MusicLibrary(
    model: MusicLibraryScreenModel.Loaded,
    onAlbumClick: (MetadataId) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    onPlaylistsClick: () -> Unit,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
) {
    val query = model.loadedSelection.query
    val shownCount = model.albums.size + model.artists.size
    Column {
        MusicControls(model, onPlaylistsClick)
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (model.selection != model.loadedSelection) {
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Updating titles" })
            }
        }
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                shownCount > 0 -> PagedCovers(
                    selection = model.loadedSelection,
                    itemCount = shownCount,
                    paging = model.paging,
                    onLoadMore = model.onLoadMore,
                    letters = model.letters,
                    onJumpTo = model.onJumpTo,
                    headerCount = if (model.listens == null) 0 else 1,
                ) {
                    model.listens?.let { listens ->
                        // Also without any, so that they appear at the top and not above it.
                        item(key = "listens", span = { GridItemSpan(maxLineSpan) }) { ListenShelves(listens, onAlbumClick, onPlay) }
                    }
                    albumItems(model.albums, onAlbumClick)
                    artistItems(model.artists, onArtistClick)
                }

                !model.loadedSelection.showsArtists && query.filterCount > 0 -> StatusScreen(
                    message = "Nothing matches these filters.",
                    actionLabel = "Clear filters",
                    onRetry = { model.changeQuery(model.selection.query.withoutFilters()) },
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
}

private fun MusicLibraryScreenModel.Loaded.changeQuery(query: LibraryQuery) = onSelectionChange(selection.copy(query = query))

/** Shows how the library is sorted and filtered, and opens a sheet to change it. */
@Composable
private fun MusicControls(
    model: MusicLibraryScreenModel.Loaded,
    onPlaylistsClick: () -> Unit,
) {
    val selection = model.selection
    val query = selection.query
    var isSheetOpen by rememberSaveable { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .focusRestorer()
            .focusGroup()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        ChoiceChip("Albums", isSelected = !selection.showsArtists, onClick = {
            model.onSelectionChange(selection.copy(showsArtists = false))
        })
        ChoiceChip("Artists", isSelected = selection.showsArtists, onClick = {
            model.onSelectionChange(selection.copy(showsArtists = true))
        })
        ChoiceChip(
            label = "Playlists",
            isSelected = false,
            icon = Icons.AutoMirrored.Filled.QueueMusic,
            onClick = onPlaylistsClick,
        )
        val order = if (selection.showsArtists) {
            if (selection.isArtistsDescending) "Z to A" else "A to Z"
        } else {
            "${query.sort.label}: ${query.sort.directionLabel(query.isDescending)}"
        }
        ChoiceChip(
            label = order,
            isSelected = false,
            icon = Icons.AutoMirrored.Filled.Sort,
            description = "Sorted by $order",
            onClick = {
                if (selection.showsArtists) {
                    model.onSelectionChange(selection.copy(isArtistsDescending = !selection.isArtistsDescending))
                } else {
                    isSheetOpen = true
                }
            },
        )
        if (!selection.showsArtists) {
            FilterChips(query, model.filters, onQueryChange = model::changeQuery)
        }
    }
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) {
            QuerySheet(
                query = query,
                filters = model.filters,
                onQueryChange = model::changeQuery,
                doneLabel = if (selection == model.loadedSelection) "Show ${model.countLabel()}" else "Show",
                onDone = { isSheetOpen = false },
            )
        }
    }
}
