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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import anystream.models.LibraryQuery
import anystream.models.MetadataId
import anystream.models.api.MusicTrack
import anystream.presentation.library.filterCount
import anystream.presentation.library.label
import anystream.presentation.library.withoutFilters
import anystream.presentation.music.ALBUM_SORTS
import anystream.presentation.music.MusicLibraryScreenModel
import anystream.presentation.music.countLabel
import anystream.ui.components.ChoiceChip
import anystream.ui.components.MessageBar
import anystream.ui.components.RefreshBox
import anystream.ui.components.RoundIconButton
import anystream.ui.components.ScreenHeader
import anystream.ui.components.UpdatingBar
import anystream.ui.components.navigationBarHeight
import anystream.ui.media.ChipRow
import anystream.ui.media.EmptyLibrary
import anystream.ui.media.FilterButton
import anystream.ui.media.FilterChips
import anystream.ui.media.LibraryFailure
import anystream.ui.media.NameOrderButton
import anystream.ui.media.NoMatches
import anystream.ui.media.SortButton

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
    val loaded = model as? MusicLibraryScreenModel.Loaded
    Column(modifier.fillMaxSize()) {
        ScreenHeader(title = loaded?.library?.name.orEmpty(), onBackClick = onBackClick, subtitle = loaded?.countLabel()) {
            if (loaded != null) MusicActions(loaded, onPlaylistsClick)
        }
        // Updates of the same kind of content must not reset the scroll position.
        AnimatedContent(targetState = model, contentKey = { it::class }) { targetState ->
            when (targetState) {
                is MusicLibraryScreenModel.Loaded -> MusicLibrary(targetState, onAlbumClick, onArtistClick, onPlay)
                MusicLibraryScreenModel.Loading -> LoadingCovers()
                is MusicLibraryScreenModel.LoadingFailed -> LibraryFailure(targetState.onRetry)
            }
        }
    }
}

@Composable
private fun MusicLibrary(
    model: MusicLibraryScreenModel.Loaded,
    onAlbumClick: (MetadataId) -> Unit,
    onArtistClick: (MetadataId) -> Unit,
    onPlay: (tracks: List<MusicTrack>, startIndex: Int) -> Unit,
) {
    val shown = model.loadedSelection
    val shownCount = model.albums.size + model.artists.size
    Column {
        MusicChips(model)
        UpdatingBar(isUpdating = model.selection != shown, label = "Updating titles")
        RefreshBox(isRefreshing = model.isRefreshing, onRefresh = model.onRefresh) {
            when {
                shownCount > 0 -> PagedGrid(
                    selection = shown,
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

                !shown.showsArtists && shown.query.filterCount > 0 -> NoMatches(
                    onClear = { model.changeQuery(model.selection.query.withoutFilters()) },
                )

                else -> EmptyLibrary(model.library.mediaKind, model.onRefresh)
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

@Composable
private fun MusicActions(
    model: MusicLibraryScreenModel.Loaded,
    onPlaylistsClick: () -> Unit,
) {
    val selection = model.selection
    if (selection.showsArtists) {
        NameOrderButton(selection.isArtistsDescending) { model.onSelectionChange(selection.copy(isArtistsDescending = it)) }
    } else {
        SortButton(ALBUM_SORTS.map { it to it.label }, selection.query, model::changeQuery)
        FilterButton(
            query = selection.query,
            filters = model.filters,
            resultLabel = model.countLabel().takeIf { selection == model.loadedSelection },
            onQueryChange = model::changeQuery,
        )
    }
    RoundIconButton(Icons.AutoMirrored.Rounded.QueueMusic, "Playlists", onPlaylistsClick, isFilled = false)
}

/** What is listed, and how it is filtered. */
@Composable
private fun MusicChips(model: MusicLibraryScreenModel.Loaded) {
    val selection = model.selection
    ChipRow {
        listOf("Albums" to false, "Artists" to true).forEach { (label, showsArtists) ->
            ChoiceChip(label, isSelected = selection.showsArtists == showsArtists, onClick = {
                model.onSelectionChange(selection.copy(showsArtists = showsArtists))
            })
        }
        if (!selection.showsArtists) FilterChips(selection.query, model.filters, onQueryChange = model::changeQuery)
    }
}
