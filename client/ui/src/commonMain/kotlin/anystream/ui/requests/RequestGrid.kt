/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.ui.requests

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.requests.RequestItem
import anystream.presentation.requests.RequestsScreenModel
import anystream.routing.Routes
import anystream.ui.components.MediaImage
import anystream.ui.components.MenuSheet
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.WatchedProgress
import anystream.ui.components.cardClickable
import anystream.ui.components.pressScale
import anystream.ui.music.CoverGrid
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.focusHighlight
import anystream.ui.util.keepsFocusInside

/** Wider than other posters, as the status is below it. */
internal val REQUEST_CARD_WIDTH = 124.dp

/** The own requests on a TV. What can be done with one opens with a long press, like the menu of every other poster. */
@Composable
internal fun RequestGrid(
    model: RequestsScreenModel,
    requests: List<RequestItem>,
    onOpen: (Routes) -> Unit,
    onWithdrawClick: (RequestItem) -> Unit,
    modifier: Modifier = Modifier,
) {
    var openMenu by remember { mutableStateOf<RequestItem?>(null) }
    CoverGrid(modifier.keepsFocusInside(), minCardWidth = REQUEST_CARD_WIDTH) {
        itemsIndexed(requests, key = { _, item -> item.id }, contentType = { _, _ -> "request" }) { index, item ->
            val menu = item.menu { onWithdrawClick(item) }
            RequestCard(
                item = item,
                onClick = { onOpen(item.route) },
                onMenuClick = { openMenu = item }.takeIf { menu.actions.isNotEmpty() },
                isFirst = index == 0,
            )
        }
        val failure = model.failure
        if (failure != null) {
            item(key = "failed", span = { GridItemSpan(maxLineSpan) }) { RetryMessage(failure, model.onRetry) }
        } else if (model.hasMore) {
            item(key = "more", span = { GridItemSpan(maxLineSpan) }) {
                val currentOnLoadMore by rememberUpdatedState(model.onLoadMore)
                LaunchedEffect(requests.size, model.isLoadingMore) { if (!model.isLoadingMore) currentOnLoadMore() }
                SettingsMessage("Loading…")
            }
        }
    }
    openMenu?.let { item ->
        MenuSheet(listOf(item.menu { onWithdrawClick(item) }), onDismiss = { openMenu = null }, item.request.title, item.asked)
    }
}

@Composable
private fun RequestCard(
    item: RequestItem,
    onClick: () -> Unit,
    onMenuClick: (() -> Unit)?,
    isFirst: Boolean,
) {
    val request = item.request
    val status = item.status
    val interactions = remember { MutableInteractionSource() }
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        Box(
            Modifier
                .fillMaxWidth()
                .aspectRatio(POSTER_ASPECT_RATIO)
                .focusHighlight(isFirst)
                .pressScale(interactions, Corners.small)
                .cardClickable(
                    title = request.title,
                    subtitle = item.scope,
                    onClick = onClick,
                    onClickLabel = "Open details",
                    onMenuClick = onMenuClick,
                    description = listOfNotNull("New".takeIf { item.isNew }, status?.text, status?.detail).joinToString("\n"),
                    interactions = interactions,
                ),
        ) {
            MediaImage(requestPosterUrls(request), request.title, Modifier.fillMaxSize())
            if (item.isNew) {
                Badge(Modifier.align(Alignment.TopEnd).padding(6.dp), containerColor = colors.primary, contentColor = Color.White) {
                    Text("New")
                }
            }
            status?.progress?.let { WatchedProgress(it, Modifier.align(Alignment.BottomCenter).clearAndSetSemantics {}) }
        }
        // The card tells it to screen readers.
        Column(Modifier.clearAndSetSemantics {}, Arrangement.spacedBy(2.dp)) {
            val small = MaterialTheme.typography.bodySmall
            CardText(request.title, MaterialTheme.typography.titleSmall, maxLines = 1)
            item.scope?.let { CardText(it, small, maxLines = 1, colors.onSurfaceVariant) }
            status?.let { CardText(it.text, small, maxLines = 4) }
            status?.detail?.let { CardText(it, small, maxLines = 3, colors.onSurfaceVariant) }
        }
    }
}

@Composable
private fun CardText(
    text: String,
    style: TextStyle,
    maxLines: Int,
    color: Color = Color.Unspecified,
) = Text(text, color = color, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
