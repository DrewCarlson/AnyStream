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
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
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
import anystream.ui.media.lettersWidth
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.prefersReducedMotion
import anystream.ui.util.screenEndMargin
import anystream.ui.util.screenMargin
import anystream.ui.util.scrollsToEnds
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch

/** Of text, larger ones would leave too few titles on the screen. */
private const val MAX_CARD_SCALE = 1.6f

/** More are loaded before this many cards are left to scroll to. */
private const val PREFETCH_DISTANCE = 40

/** Larger text needs wider cards, so there are fewer columns. */
@Composable
internal fun Dp.withTextSize(): Dp = this * LocalDensity.current.fontScale.coerceIn(1f, MAX_CARD_SCALE)

/** [withTextSize], but at least two cards are next to each other. A single one would fill the screen of a small phone. */
@Composable
internal fun Dp.asCardWidth(): Dp {
    val available = LocalWindowInfo.current.containerDpSize.width - screenMargin - screenEndMargin
    // The grid rounds to whole pixels, so exactly half could be too wide.
    return minOf(withTextSize(), (available - windowSize.cardSpacing) / 2 - 1.dp).coerceAtLeast(this)
}

/** @param minCardWidth with text of the usual size. */
@Composable
internal fun CoverGrid(
    modifier: Modifier = Modifier,
    state: LazyGridState = rememberLazyGridState(),
    minCardWidth: Dp = windowSize.posterWidth,
    content: LazyGridScope.() -> Unit,
) {
    val size = windowSize
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minCardWidth.asCardWidth()),
        state = state,
        modifier = modifier.fillMaxSize().scrollsToEnds(state),
        verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
        contentPadding = gridPadding(),
        content = content,
    )
}

/**
 * Where a [CoverGrid] is about to be, with [aspectRatio] of its pictures.
 *
 * @param hasLetters keeps room for [WithLetters], which most libraries have enough titles for.
 */
@Composable
internal fun LoadingCovers(
    aspectRatio: Float = 1f,
    minCardWidth: Dp = windowSize.posterWidth,
    hasLetters: Boolean = false,
) = Skeleton {
    SkeletonGrid(
        modifier = if (hasLetters) Modifier.padding(end = lettersWidth) else Modifier,
        aspectRatio = aspectRatio,
        minCardWidth = minCardWidth.asCardWidth(),
    )
}

/**
 * A card appears and disappears gently when the titles change. It never flies to another place, which would be anywhere in the grid.
 * On TVs everything stands still, the focus already moves there.
 */
@Composable
context(item: LazyGridItemScope)
internal fun Modifier.cardMotion(): Modifier {
    if (prefersReducedMotion() || LocalKeyFocus.current.isTelevision) return this
    return with(item) { animateItem(fadeInSpec = Motion.enter(), placementSpec = null, fadeOutSpec = Motion.exit()) }
}

/** Of a list, whose rows make room for each other. They stand still on TVs as well. */
@Composable
context(item: LazyItemScope)
internal fun Modifier.rowMotion(): Modifier {
    if (prefersReducedMotion() || LocalKeyFocus.current.isTelevision) return this
    return with(item) { animateItem(fadeInSpec = null, placementSpec = Motion.enter(), fadeOutSpec = Motion.exit()) }
}

/** Scrolls up when the tab of this grid is selected again. */
@Composable
internal fun ScrollToTopEffect(
    state: LazyGridState,
    requests: Flow<Unit>,
) {
    val isReduced = prefersReducedMotion()
    LaunchedEffect(state, requests, isReduced) {
        // Touching the screen cancels the scrolling, but not listening for the next request.
        requests.collect { launch { if (isReduced) state.scrollToItem(0) else state.animateScrollToItem(0) } }
    }
}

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
    letters: Map<String, Int>? = emptyMap(),
    onJumpTo: (offset: Int) -> Unit = {},
    headerCount: Int = 0,
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
    items: LazyGridScope.() -> Unit,
) = WithLetters(selection, letters, onJumpTo, itemCount, paging, modifier, headerCount) { gridState, gridModifier ->
    ScrollToTopEffect(gridState, scrollToTopRequests)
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
            item(key = "paging", contentType = "paging", span = { GridItemSpan(maxLineSpan) }) {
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
    firstRow: Boolean = true,
    subtitle: (MusicAlbum) -> String? = MusicAlbum::artist,
) = itemsIndexed(albums, key = { _, album -> album.id.value }, contentType = { _, _ -> "card" }) { index, album ->
    AlbumCard(album, onAlbumClick, Modifier.cardMotion(), isFirst = firstRow && index == 0, subtitle = subtitle(album))
}

internal fun LazyGridScope.artistItems(
    artists: List<MusicArtist>,
    onArtistClick: (MetadataId) -> Unit,
) = itemsIndexed(artists, key = { _, artist -> artist.id.value }, contentType = { _, _ -> "card" }) { index, artist ->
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
        modifier = Modifier.cardMotion(),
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
