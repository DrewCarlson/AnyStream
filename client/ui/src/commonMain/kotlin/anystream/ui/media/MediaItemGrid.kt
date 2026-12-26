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

import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.presentation.library.Paging
import anystream.presentation.media.MediaCardModel
import anystream.ui.components.PosterCard
import anystream.ui.music.PagedGrid
import anystream.ui.music.cardMotion
import anystream.ui.util.windowSize
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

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
    letters: Map<String, Int>? = emptyMap(),
    onJumpTo: (offset: Int) -> Unit = {},
    scrollToTopRequests: Flow<Unit> = emptyFlow(),
) {
    PagedGrid(
        selection = selection,
        itemCount = cards.size,
        paging = paging,
        onLoadMore = onLoadMore,
        modifier = modifier,
        minCardWidth = windowSize.minGridPosterWidth,
        letters = letters,
        onJumpTo = onJumpTo,
        headerCount = if (header == null) 0 else 1,
        scrollToTopRequests = scrollToTopRequests,
    ) {
        if (header != null) item(key = "header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
        itemsIndexed(cards, key = { _, card -> card.metadataId.value }, contentType = { _, _ -> "card" }) { index, card ->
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
                modifier = Modifier.cardMotion(),
            )
        }
    }
}
