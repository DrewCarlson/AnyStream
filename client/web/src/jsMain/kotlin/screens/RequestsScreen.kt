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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.OverflowMenu
import anystream.components.media.DownloadProgress
import anystream.components.media.WITHDRAW
import anystream.components.settings.QuestionFrame
import anystream.models.api.MediaRequest
import anystream.presentation.requests.RequestItem
import anystream.presentation.requests.RequestStatus
import anystream.presentation.requests.RequestsScreenModel
import anystream.presentation.requests.route
import anystream.presentation.requests.withdrawQuestion
import anystream.routing.address
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

private const val TITLE = "Requests"

/** What the user has requested, and what became of it. */
@Composable
fun RequestsScreen(model: RequestsScreenModel) {
    ShowFeedback(model.feedback)
    val requests = model.requests
    val failure = model.failure
    when {
        requests != null -> OwnRequestList(model, requests)
        failure != null -> ListPageError(TITLE, failure, onRetry = model.onRetry)
        else -> ListPage(TITLE) { Loading { Div({ classes("as-own-requests") }) { ListRowsSkeleton() } } }
    }
}

@Composable
private fun OwnRequestList(
    model: RequestsScreenModel,
    requests: List<RequestItem>,
) {
    val router = Router.current
    var withdrawnId by remember { mutableStateOf<Int?>(null) }
    val focus = rememberRowFocus(requests.map { it.id }) { id -> requests.any { it.id == id && it.isBusy } }
    ListPage(TITLE) {
        if (requests.isEmpty()) {
            EmptyState(
                icon = "bi-inbox",
                title = RequestsScreenModel.EMPTY_TITLE,
                body = RequestsScreenModel.EMPTY_TEXT,
                action = EmptyAction("Search") { router.navigate("/search") },
            )
        }
        Ul({
            classes("list-unstyled", "as-own-requests")
            attr("aria-label", TITLE)
            ref {
                focus.list = it
                onDispose { focus.list = null }
            }
        }) {
            requests.forEach { item ->
                key(item.id) {
                    OwnRequestRow(
                        item = item,
                        onWithdraw = { withdrawnId = item.id }.takeIf { item.onWithdraw != null },
                        onRequestAgain = item.onRequestAgain?.let { onRequestAgain ->
                            {
                                focus.note(item.id)
                                onRequestAgain()
                            }
                        },
                    )
                }
            }
        }
        model.failure?.let { ErrorBar(it, model.onRetry) }
        if (model.hasMore && model.failure == null) MoreButton(model.isLoadingMore, model.onLoadMore)
    }
    val withdrawn = requests.find { it.id == withdrawnId }
    withdrawn?.onWithdraw?.let { onWithdraw ->
        QuestionFrame(
            title = withdrawn.request.withdrawQuestion,
            text = null,
            confirm = WITHDRAW,
            onConfirm = {
                withdrawnId = null
                focus.note(withdrawn.id)
                onWithdraw()
            },
            onDismiss = { withdrawnId = null },
        )
    }
}

@Composable
private fun OwnRequestRow(
    item: RequestItem,
    onWithdraw: (() -> Unit)?,
    onRequestAgain: (() -> Unit)?,
) {
    val request = item.request
    val url = item.route.address
    Li({
        classes("as-list-row")
        attr("tabindex", "-1")
    }) {
        CardLink(url, {
            classes("as-request-picture")
            // The title next to it has the same target.
            attr("tabindex", "-1")
            attr("aria-hidden", "true")
        }) { RequestPoster(request) }
        Div({ classes("as-list-text") }) {
            H2 {
                CardLink(url, {}) { Text(request.title) }
                request.year?.let { Span({ classes("as-wanted-year") }) { Text(it.toString()) } }
            }
            P { Text(listOfNotNull(item.scope, item.asked).joinToString(" · ")) }
            item.status?.let { RequestStatusText(it) }
        }
        if (item.isNew) Span({ classes("as-list-tag", "is-new") }) { Text("New") }
        val actions = listOfNotNull(
            onRequestAgain?.let {
                ContextMenuItem.action("Request again", icon = "bi-arrow-clockwise", disabled = item.isBusy, onClick = it)
            },
            onWithdraw?.let { ContextMenuItem.action(WITHDRAW, icon = "bi-x-circle", disabled = item.isBusy, onClick = it) },
        )
        OverflowMenu(listOf(actions), label = "More for ${request.title}", tooltip = "More")
    }
}

/** The picture of the server when it has one, which is some time after the title was added. */
@Composable
internal fun RequestPoster(request: MediaRequest) {
    if (request.metadataId == null) {
        TitlePoster(null, request.posterUrl, request.title)
    } else {
        DownloadPoster(request.metadataId, request.title, request.posterUrl)
    }
}

@Composable
internal fun RequestStatusText(status: RequestStatus) {
    Div({ classes("as-request-status") }) {
        Div { Text(status.text) }
        status.progress?.let { DownloadProgress(it) }
        status.detail?.let { Div({ classes("as-request-answer") }) { Text(it) } }
    }
}

@Composable
internal fun MoreButton(
    isLoading: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary", "as-list-more")
        type(ButtonType.Button)
        if (isLoading) disabled()
        onClick { onClick() }
    }) { Text("Show more") }
}
