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

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import anystream.presentation.requests.RequestItem
import anystream.presentation.requests.RequestsScreenModel
import anystream.routing.Routes
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.components.MenuAction
import anystream.ui.components.MenuGroup
import anystream.ui.components.OverflowMenu
import anystream.ui.components.POSTER_ASPECT_RATIO
import anystream.ui.components.ScreenHeader
import anystream.ui.music.LoadingCovers
import anystream.ui.music.rowMotion
import anystream.ui.profile.LoadingList
import anystream.ui.server.ServerPageBox
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.listWidth

/** What the user has requested. */
@Composable
internal fun RequestsScreen(
    model: RequestsScreenModel,
    onOpen: (Routes) -> Unit,
    onSearchClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val requests = model.requests
    val failure = model.failure
    val isTelevision = LocalKeyFocus.current.isTelevision
    var withdrawnId by remember { mutableStateOf<Int?>(null) }
    ServerPageBox(model.feedback, modifier) {
        Column(Modifier.fillMaxSize()) {
            ScreenHeader(title = "Requests", onBackClick = onBackClick, modifier = if (isTelevision) Modifier else Modifier.listWidth())
            when {
                requests == null && failure != null -> ErrorState(failure, model.onRetry)

                requests == null -> if (isTelevision) LoadingCovers(POSTER_ASPECT_RATIO, REQUEST_CARD_WIDTH) else LoadingList()

                requests.isEmpty() && failure == null -> EmptyState(
                    message = "${RequestsScreenModel.EMPTY_TITLE}. ${RequestsScreenModel.EMPTY_TEXT}",
                    icon = Icons.Rounded.CloudDownload,
                    actionLabel = "Search",
                    onAction = onSearchClick,
                )

                isTelevision -> RequestGrid(model, requests, onOpen, onWithdrawClick = { withdrawnId = it.id })

                else -> RequestList(requests.size, model.hasMore, model.isLoadingMore, failure, model.onLoadMore, model.onRetry) {
                    items(requests, key = { it.id }, contentType = { "request" }) { item ->
                        RequestItemRow(
                            item = item,
                            onClick = { onOpen(item.route) },
                            onWithdrawClick = { withdrawnId = item.id },
                            isFirst = item === requests.first(),
                            modifier = Modifier.rowMotion(),
                        )
                    }
                }
            }
        }
    }
    withdrawnId?.let { id ->
        val item = requests?.find { it.id == id }
        val onWithdraw = item?.onWithdraw
        if (item == null || onWithdraw == null) {
            // The download has started in the meantime. The question doesn't come back by itself.
            LaunchedEffect(Unit) { withdrawnId = null }
        } else {
            WithdrawQuestion(item.request, onWithdraw, onDismiss = { withdrawnId = null })
        }
    }
}

/** What can be done with a request, empty while something is done. */
internal fun RequestItem.menu(onWithdrawClick: () -> Unit): MenuGroup {
    if (isBusy) return MenuGroup()
    return MenuGroup(
        onRequestAgain?.let { MenuAction("Request again", Icons.Rounded.Refresh, onClick = it) },
        onWithdraw?.let { MenuAction("Withdraw request", Icons.Rounded.CloudOff, onClick = onWithdrawClick) },
    )
}

@Composable
private fun RequestItemRow(
    item: RequestItem,
    onClick: () -> Unit,
    onWithdrawClick: () -> Unit,
    isFirst: Boolean,
    modifier: Modifier = Modifier,
) = RequestTitleRow(
    request = item.request,
    scope = item.scope,
    isFirst = isFirst,
    onClick = onClick,
    modifier = modifier.listWidth(),
    isNew = item.isNew,
    end = {
        OverflowMenu(
            groups = listOf(item.menu(onWithdrawClick)),
            label = "More options for ${item.request.title}",
            title = item.request.title,
            isFilled = false,
        )
    },
) {
    item.status?.let { StatusLines(it.text, it.detail, it.progress, isLarge = false) }
    SecondaryText(item.asked)
}
