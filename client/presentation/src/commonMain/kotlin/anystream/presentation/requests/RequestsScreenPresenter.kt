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
package anystream.presentation.requests

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.MediaKind
import anystream.models.RequestProgress
import anystream.models.RequestScope
import anystream.models.api.CreateRequestBody
import anystream.models.api.MediaRequest
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerActions
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.launch
import kotlin.time.Instant

data class RequestsScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    /** See [TitleStatusProps.isVisible]. */
    val isVisible: Boolean = true,
    val onRequestSent: () -> Unit = {},
)

/** What the user has requested. */
@SingleIn(AppScope::class)
@Inject
class RequestsScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<RequestsScreenProps, RequestsScreenModel> {
    private class Content(
        client: AnyStreamClient,
    ) {
        var isLoaded by mutableStateOf(false)

        /** Those whose news appeared while the list was open or that were there when it was opened. */
        var newIds by mutableStateOf(emptySet<Int>())
        val pager = CursorPager<MediaRequest, String> { cursor -> client.requests.getOwn(cursor).run { CursorPage(requests, nextCursor) } }

        suspend fun refresh() {
            pager.refresh()
            if (!pager.state.value.failed) isLoaded = true
        }
    }

    @Composable
    override fun model(props: RequestsScreenProps): RequestsScreenModel {
        val scope = rememberCoroutineScope()
        val actions = remember { ServerActions(scope) }
        val content = remember {
            (props.lastLoaded.content as? Content)?.apply { newIds = emptySet() }
                ?: Content(client).also { props.lastLoaded.content = it }
        }
        val state by content.pager.state.collectAsState()
        val isPaused by client.notifications.isPaused.collectAsState()
        val isWatched = props.isVisible && !isPaused
        var isLoadingMore by remember { mutableStateOf(false) }
        var busyId by remember { mutableStateOf<Int?>(null) }
        val requests = state.items

        LaunchedEffect(content) {
            client.requests.changes
                .conflate()
                .collect { content.refresh() }
        }
        KeepUpToDate(requests.any { it.isRunning }, requests.any { it.isLoading }, isWatched) { content.refresh() }
        val unseen = requests.unseen()
        LaunchedEffect(unseen, isWatched) {
            if (!isWatched || unseen.isEmpty()) return@LaunchedEffect
            content.newIds += unseen.keys
            attempt { client.requests.markSeen(unseen) }
        }

        fun change(
            request: MediaRequest,
            explain: (Throwable) -> String,
            action: suspend () -> String,
        ) {
            if (actions.isRunning) return
            busyId = request.id
            actions.run(explain) {
                try {
                    action()
                } finally {
                    content.refresh()
                    busyId = null
                }
            }
        }
        return RequestsScreenModel(
            requests = if (content.isLoaded) {
                requests.map { request ->
                    RequestItem(
                        request = request,
                        status = request.status(),
                        isNew = request.id in content.newIds,
                        isBusy = request.id == busyId,
                        onWithdraw = if (!request.canWithdraw) {
                            null
                        } else {
                            {
                                change(request, Throwable::withdrawExplanation) {
                                    client.requests.withdraw(request.id)
                                    WITHDRAWN
                                }
                            }
                        },
                        onRequestAgain = if (!request.canBeRepeated(requests)) {
                            null
                        } else {
                            {
                                change(request, Throwable::requestExplanation) {
                                    client.requestAgain(request)?.also { props.onRequestSent() }?.let { REQUESTED } ?: NEWER_SEASON
                                }
                            }
                        },
                    )
                }
            } else {
                null
            },
            hasMore = state.hasMore,
            isLoadingMore = isLoadingMore,
            failure = "Couldn't load your requests".takeIf { state.failed && !state.loading },
            feedback = actions.feedback,
            onLoadMore = {
                if (!isLoadingMore) {
                    isLoadingMore = true
                    scope.launch { content.pager.loadMore() }.invokeOnCompletion { isLoadingMore = false }
                }
            },
            onRetry = { scope.launch { content.refresh() } },
        )
    }
}

private const val NEWER_SEASON = "There's a newer season by now. Open the show to request it."

private fun List<MediaRequest>.unseen(): Map<Int, Instant> =
    filter { it.isUnseen }.mapNotNull { request -> request.newsAt?.let { request.id to it } }.toMap()

/** Whether it was denied and hasn't been requested again. */
private fun MediaRequest.canBeRepeated(all: List<MediaRequest>): Boolean =
    progress == RequestProgress.DENIED &&
        all.none { it.isActive && it.remoteId == remoteId && (it.season == season || it.season == null) }

/** @return null when the season isn't the latest one anymore, which is all that can be requested. */
private suspend fun AnyStreamClient.requestAgain(request: MediaRequest): MediaRequest? {
    val scope = when {
        request.mediaKind == MediaKind.MOVIE -> null
        request.season == null -> RequestScope.ALL_EPISODES
        else -> RequestScope.LATEST_SEASON
    }
    if (scope == RequestScope.LATEST_SEASON && requests.getOptions(request.remoteId).latestSeason?.number != request.season) return null
    return requests.create(CreateRequestBody(request.remoteId, scope))
}
