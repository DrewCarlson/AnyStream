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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MetadataId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicArtist
import anystream.presentation.library.Paging
import anystream.presentation.music.albumCountLabel
import anystream.ui.components.PosterCard
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonGrid
import anystream.ui.components.gridPadding
import anystream.ui.media.WithLetters
import anystream.ui.theme.Space
import anystream.ui.util.windowSize

/** More are loaded before this many cards are left to scroll to. */
private const val PREFETCH_DISTANCE = 40

@Composable
internal fun CoverGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    minCardWidth: Dp = windowSize.posterWidth,
    content: LazyGridScope.() -> Unit,
) {
    val size = windowSize
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minCardWidth),
        state = state,
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
        contentPadding = gridPadding(),
        content = content,
    )
}

/** Where a [CoverGrid] is about to be, with [aspectRatio] of its pictures. */
@Composable
internal fun LoadingCovers(aspectRatio: Float = 1f) =
    Skeleton { SkeletonGrid(aspectRatio = aspectRatio, minCardWidth = windowSize.posterWidth) }

/**
 * Loads more while scrolling to the end. Another [selection] starts at the top.
 *
 * @param headerCount how many items of the grid are above the titles.
 * @param letters the place of the first item of each letter, to jump to it. [onJumpTo] has to load the items up to there.
 */
@Composable
internal fun PagedGrid(
    selection: Any,
    itemCount: Int,
    paging: Paging,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    minCardWidth: Dp = windowSize.posterWidth,
    letters: Map<String, Int> = emptyMap(),
    onJumpTo: (offset: Int) -> Unit = {},
    headerCount: Int = 0,
    items: LazyGridScope.() -> Unit,
) = WithLetters(selection, letters, onJumpTo, itemCount, paging, modifier, headerCount) { gridState, gridModifier ->
    val isNearEnd by remember(gridState) {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= layout.totalItemsCount - PREFETCH_DISTANCE
        }
    }
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(isNearEnd, paging, itemCount) {
        if (isNearEnd && paging == Paging.READY) currentOnLoadMore()
    }
    CoverGrid(gridModifier, gridState, minCardWidth) {
        items()
        if (paging != Paging.COMPLETE) {
            item(key = "paging", span = { GridItemSpan(maxLineSpan) }) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(Space.m),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    if (paging == Paging.FAILED) {
                        Text("Couldn't load more titles.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        TextButton(onClick = onLoadMore) { Text("Try again") }
                    } else {
                        CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading more titles" })
                    }
                }
            }
        }
    }
}

internal fun LazyGridScope.albumItems(
    albums: List<MusicAlbum>,
    onAlbumClick: (MetadataId) -> Unit,
    subtitle: (MusicAlbum) -> String? = MusicAlbum::artist,
) = itemsIndexed(albums, key = { _, album -> album.id.value }) { index, album ->
    AlbumCard(album, onAlbumClick, Modifier.animateItem(), isFirst = index == 0, subtitle = subtitle(album))
}

internal fun LazyGridScope.artistItems(
    artists: List<MusicArtist>,
    onArtistClick: (MetadataId) -> Unit,
) = itemsIndexed(artists, key = { _, artist -> artist.id.value }) { index, artist ->
    PosterCard(
        title = artist.name,
        mediaId = artist.coverId ?: artist.id,
        onClick = { onArtistClick(artist.id) },
        onPlayClick = null,
        onClickLabel = "Open artist",
        aspectRatio = 1f,
        width = Dp.Unspecified,
        isFirst = index == 0,
        subtitle = albumCountLabel(artist.albumCount),
        modifier = Modifier.animateItem(),
    )
}

@Composable
internal fun AlbumCard(
    album: MusicAlbum,
    onAlbumClick: (MetadataId) -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = Dp.Unspecified,
    isFirst: Boolean = false,
    subtitle: String? = album.artist,
) {
    PosterCard(
        title = album.title,
        mediaId = album.coverId ?: album.id,
        onClick = { onAlbumClick(album.id) },
        onPlayClick = null,
        onClickLabel = "Open album",
        aspectRatio = 1f,
        width = width,
        isFirst = isFirst,
        subtitle = subtitle,
        modifier = modifier,
    )
}
