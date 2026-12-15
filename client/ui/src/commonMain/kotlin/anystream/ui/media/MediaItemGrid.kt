/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.library.Paging
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.PosterCard
import anystream.ui.components.navigationBarHeight
import anystream.ui.util.windowSize

/** More are loaded before this many titles are left to scroll to. */
private const val PREFETCH_DISTANCE = 40

@Composable
internal fun MediaItemGrid(
    cards: List<MediaCardModel>,
    paging: Paging,
    onLoadMore: () -> Unit,
    onMediaClick: (metadataId: MetadataId) -> Unit,
    onPlayMediaClick: (mediaLinkId: MediaLinkId) -> Unit,
    onMenuClick: (MediaCardModel) -> Unit,
    modifier: Modifier = Modifier,
    selection: Any = Unit,
    header: (@Composable () -> Unit)? = null,
    // Another selection starts at the top.
    gridState: LazyGridState = key(selection) { rememberLazyGridState() },
) {
    val isNearEnd by remember(gridState) {
        derivedStateOf {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: 0
            lastVisible >= layout.totalItemsCount - PREFETCH_DISTANCE
        }
    }
    val currentOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(isNearEnd, paging, cards.size) {
        if (isNearEnd && paging == Paging.READY) currentOnLoadMore()
    }
    val size = windowSize
    LazyVerticalGrid(
        columns = GridCells.Adaptive(size.minGridPosterWidth),
        state = gridState,
        modifier = modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp + navigationBarHeight()),
    ) {
        if (header != null) item(key = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
        itemsIndexed(cards, key = { _, card -> card.metadataId.value }) { index, card ->
            PosterCard(
                title = card.title,
                mediaId = card.metadataId,
                onClick = { onMediaClick(card.metadataId) },
                onPlayClick = card.mediaLinkId?.let { { onPlayMediaClick(it) } },
                width = Dp.Unspecified,
                isFirst = index == 0 && header == null,
                subtitle = card.subtitle,
                state = card.state,
                onMenuClick = { onMenuClick(card) }.takeIf { card.actions.isNotEmpty() },
                modifier = Modifier.animateItem(),
            )
        }
        if (paging != Paging.COMPLETE) {
            item(key = "paging", span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (paging == Paging.FAILED) {
                        TextButton(onClick = onLoadMore) { Text("Couldn't load more. Retry") }
                    } else {
                        CircularProgressIndicator(Modifier.semantics { contentDescription = "Loading more titles" })
                    }
                }
            }
        }
    }
}
