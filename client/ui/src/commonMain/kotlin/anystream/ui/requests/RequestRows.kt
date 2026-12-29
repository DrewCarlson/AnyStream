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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Badge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.MediaRequest
import anystream.ui.components.MediaImage
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsMessage
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalImageProvider
import anystream.ui.util.fadesAtEnds
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.keepsFocusInside
import anystream.ui.util.listWidth
import anystream.ui.util.navigationBarHeight
import anystream.ui.util.scrollsToEnds

internal val MediaRequest.nameWithYear: String get() = listOfNotNull(title, year?.toString()).joinToString(" · ")

/** The server has the picture of a title that it knows, the others come from the metadata provider. */
@Composable
internal fun requestPosterUrls(request: MediaRequest): List<String> {
    val images = LocalImageProvider.current
    return remember(images, request.metadataId, request.posterUrl) {
        listOfNotNull(request.metadataId?.let { images.url("poster", it, 300) }, request.posterUrl)
    }
}

@Composable
internal fun RequestPoster(
    request: MediaRequest,
    modifier: Modifier = Modifier,
) = MediaImage(requestPosterUrls(request), title = "", modifier.size(width = 56.dp, height = 84.dp).clip(Corners.small))

/** A title in a list, which opens its page. What can be done with the request is in [end]. */
@Composable
internal fun RequestTitleRow(
    request: MediaRequest,
    scope: String?,
    isFirst: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isNew: Boolean = false,
    focus: FocusRequester = remember { FocusRequester() },
    end: @Composable () -> Unit = {},
    details: @Composable () -> Unit,
) {
    Row(modifier.padding(horizontal = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier = Modifier
                .weight(1f)
                .keepsFocus(isFirst)
                .focusRequester(focus)
                .focusShape(Corners.small)
                .clickable(onClickLabel = "Open details", role = Role.Button, onClick = onClick)
                .padding(Space.xs),
            horizontalArrangement = Arrangement.spacedBy(Space.s),
        ) {
            RequestPoster(request)
            Column(Modifier.weight(1f), Arrangement.spacedBy(Space.xxs)) {
                Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = request.nameWithYear,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (isNew) Badge(containerColor = colors.primary, contentColor = Color.White) { Text("New") }
                }
                if (scope != null) SecondaryText(scope)
                details()
            }
        }
        end()
    }
}

@Composable
internal fun SecondaryText(
    text: String,
    modifier: Modifier = Modifier,
) = Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)

/** Requests, and the next ones once the end is in sight. */
@Composable
internal fun RequestList(
    count: Int,
    hasMore: Boolean,
    isLoadingMore: Boolean,
    failure: String?,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    rows: LazyListScope.() -> Unit,
) {
    val state = rememberLazyListState()
    LazyColumn(
        state = state,
        modifier = Modifier
            .keepsFocusInside()
            .fillMaxSize()
            .fadesAtEnds(state)
            .scrollsToEnds(state),
        contentPadding = PaddingValues(bottom = Space.l + navigationBarHeight()),
    ) {
        rows()
        if (failure != null) {
            item(key = "failed") { RetryMessage(failure, onRetry, Modifier.listWidth()) }
        } else if (hasMore) {
            item(key = "more") {
                val currentOnLoadMore by rememberUpdatedState(onLoadMore)
                LaunchedEffect(count, isLoadingMore) { if (!isLoadingMore) currentOnLoadMore() }
                SettingsMessage("Loading…", Modifier.listWidth())
            }
        }
    }
}
