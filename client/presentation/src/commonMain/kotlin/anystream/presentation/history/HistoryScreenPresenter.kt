/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.presentation.history

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.MediaKind
import anystream.models.api.HistoryEntry
import anystream.presentation.core.LastLoaded
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class HistoryScreenProps(
    val lastLoaded: LastLoaded = LastLoaded(),
    val onStatsClicked: () -> Unit = {},
)

@SingleIn(AppScope::class)
@Inject
class HistoryScreenPresenter(
    private val client: AnyStreamClient,
) : Presenter<HistoryScreenProps, HistoryScreenModel> {
    private class Content(
        val pager: CursorPager<HistoryEntry, String>,
    ) {
        var isLoaded by mutableStateOf(false)

        /** Pages that were requested before can still contain them. */
        var deletedIds by mutableStateOf(emptySet<Int>())
    }

    @Composable
    override fun model(props: HistoryScreenProps): HistoryScreenModel {
        val scope = rememberCoroutineScope()
        val content = remember {
            props.lastLoaded.content as? Content
                ?: Content(CursorPager { cursor -> client.user.getHistory(cursor).run { CursorPage(entries, nextCursor) } })
                    .also { props.lastLoaded.content = it }
        }
        val pager = content.pager
        val state by pager.state.collectAsState()
        var refreshes by remember { mutableIntStateOf(0) }
        var isUpToDate by remember { mutableStateOf(false) }
        var hasFailedToDelete by remember { mutableStateOf(false) }
        var areListensCleared by remember { mutableStateOf(false) }
        val libraries by client.library.libraries.collectAsState()

        LaunchedEffect(refreshes) {
            pager.refresh()
            if (pager.state.value.failed) return@LaunchedEffect
            isUpToDate = true
            content.isLoaded = true
        }

        fun loadMore() {
            if (!pager.state.value.loading) scope.launch { pager.loadMore() }
        }

        fun delete(
            onFailure: () -> Unit = {},
            request: suspend () -> Unit,
        ) {
            hasFailedToDelete = false
            areListensCleared = false
            scope.launch {
                try {
                    // Leaving the screen must not keep what the user wanted to hide.
                    withContext(NonCancellable) { request() }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    hasFailedToDelete = true
                    onFailure()
                }
            }
        }

        return HistoryScreenModel(
            entries = if (content.isLoaded) state.items.filterNot { it.id in content.deletedIds } else null,
            hasMore = state.hasMore,
            isLoading = state.loading,
            hasFailedToLoad = state.failed,
            hasFailedToDelete = hasFailedToDelete,
            onLoadMore = ::loadMore,
            onRetry = { if (isUpToDate) loadMore() else refreshes += 1 },
            onDelete = { entry ->
                content.deletedIds += entry.id
                delete(onFailure = { content.deletedIds -= entry.id }) { client.user.deleteHistoryEntry(entry.id) }
            },
            onDeleteAll = {
                delete {
                    client.user.deleteHistory()
                    pager.clear()
                }
            },
            onClearListens = {
                delete {
                    client.musicListens.deleteListens()
                    areListensCleared = true
                }
            }.takeIf { libraries.any { it.mediaKind == MediaKind.MUSIC } },
            areListensCleared = areListensCleared,
            onStatsClicked = props.onStatsClicked,
        )
    }
}
