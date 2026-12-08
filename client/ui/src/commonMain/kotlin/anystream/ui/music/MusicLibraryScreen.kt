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
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import anystream.presentation.library.Paging
import anystream.presentation.library.directionLabel
import anystream.presentation.library.filterCount
import anystream.presentation.library.isDescending
import anystream.presentation.library.label
import anystream.presentation.library.withoutFilters
import anystream.presentation.music.ALBUM_SORTS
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
import anystream.ui.media.ChoiceGroup
import anystream.ui.media.OptionalChoiceGroup
import anystream.ui.media.RemovableChip

/** More are loaded before this many covers are left to scroll to. */
private const val PREFETCH_DISTANCE = 40

@Composable
internal fun MusicLibraryScreen(
    model: MusicLibraryScreenModel,
    onAlbumClick: (MetadataId) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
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
                is MusicLibraryScreenModel.Loaded -> MusicLibrary(targetState, onAlbumClick, onArtistClick)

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
) {
    val query = model.loadedSelection.query
    Column {
        MusicControls(model)
        Box(Modifier.fillMaxWidth().height(2.dp)) {
            if (model.selection != model.loadedSelection) {
                LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Updating titles" })
            }
        }
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                model.albums.isNotEmpty() || model.artists.isNotEmpty() -> Covers(model, onAlbumClick, onArtistClick)

                !model.loadedSelection.showsArtists && query.filterCount > 0 -> StatusScreen(
                    message = "Nothing matches these filters.",
                    actionLabel = "Clear filters",
                    onRetry = { model.changeQuery { withoutFilters() } },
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

private fun MusicLibraryScreenModel.Loaded.changeQuery(change: LibraryQuery.() -> LibraryQuery) =
    onSelectionChange(selection.copy(query = selection.query.change()))

@Composable
private fun Covers(
    model: MusicLibraryScreenModel.Loaded,
    onAlbumClick: (MetadataId) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
) {
    // Another selection starts at the top.
    val gridState = key(model.loadedSelection) { rememberLazyGridState() }
    val isNearEnd by remember(gridState) {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= layout.totalItemsCount - PREFETCH_DISTANCE
        }
    }
    LaunchedEffect(isNearEnd, model.paging, model.albums.size, model.artists.size) {
        if (isNearEnd && model.paging == Paging.READY) model.onLoadMore()
    }
    CoverGrid(state = gridState) {
        albumItems(model.albums, onAlbumClick)
        artistItems(model.artists, onArtistClick)
        if (model.paging != Paging.COMPLETE) {
            item(key = "paging", span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) {
                    if (model.paging == Paging.FAILED) {
                        TextButton(onClick = model.onLoadMore) { Text("Couldn't load more. Retry") }
                    } else {
                        CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading more titles" })
                    }
                }
            }
        }
    }
}

/** Shows how the library is sorted and filtered, and opens a sheet to change it. */
@Composable
private fun MusicControls(model: MusicLibraryScreenModel.Loaded) {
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
            query.genre?.let { id ->
                RemovableChip(
                    model.filters.genres
                        .firstOrNull { it.id == id }
                        ?.name ?: "Genre",
                ) { model.changeQuery { copy(genre = null) } }
            }
            query.decade?.let { decade -> RemovableChip("${decade}s") { model.changeQuery { copy(decade = null) } } }
        }
    }
    if (isSheetOpen) {
        BottomSheet(onDismiss = { isSheetOpen = false }) { MusicSheet(model, onDone = { isSheetOpen = false }) }
    }
}

/** Every choice is applied at once, the button only leads back to the result. */
@Composable
private fun MusicSheet(
    model: MusicLibraryScreenModel.Loaded,
    onDone: () -> Unit,
) {
    val query = model.selection.query
    val isUsuallyDescending = LibraryQuery(query.sort).isDescending
    Column(
        modifier = Modifier.padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ChoiceGroup(
            title = "Sort by",
            options = ALBUM_SORTS.map { it to it.label },
            selected = query.sort,
            takesFocus = true,
            onSelect = { model.changeQuery { copy(sort = it, descending = null) } },
        )
        ChoiceGroup(
            title = "Order",
            options = listOf(isUsuallyDescending, !isUsuallyDescending).map { it to query.sort.directionLabel(it) },
            selected = query.isDescending,
            onSelect = { model.changeQuery { copy(descending = it) } },
        )
        OptionalChoiceGroup(
            title = "Genre",
            options = model.filters.genres.map { it.id to it.name },
            selected = query.genre,
            onSelect = { model.changeQuery { copy(genre = it) } },
        )
        OptionalChoiceGroup(
            title = "Decade",
            options = model.filters.decades
                .sortedDescending()
                .map { it to "${it}s" },
            selected = query.decade,
            onSelect = { model.changeQuery { copy(decade = it) } },
        )
        TextButton(onClick = onDone, modifier = Modifier.align(Alignment.End)) {
            Text(if (model.selection == model.loadedSelection) "Show ${model.countLabel()}" else "Show")
        }
    }
}
