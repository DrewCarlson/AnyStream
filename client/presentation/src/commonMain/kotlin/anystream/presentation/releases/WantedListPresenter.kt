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
package anystream.presentation.releases

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.WantedState
import anystream.models.api.WantedCount
import anystream.models.api.WantedKey
import anystream.models.api.WantedListItem
import anystream.models.api.WantedStatus
import anystream.presentation.core.Presenter
import anystream.presentation.server.ServerFeedback
import anystream.presentation.server.details
import anystream.presentation.server.filterLabel
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds

/** Searches change what is known without telling it. */
private val REFRESH_INTERVAL = 30.seconds

data object WantedListProps

class WantedListModel(
    /** Null until they are loaded. */
    val items: List<WantedItemModel>?,
    /** What is worth choosing, the last one shows everything. */
    val filters: List<WantedFilterModel>,
    val hasMore: Boolean,
    val isLoading: Boolean,
    val hasFailed: Boolean,
    val feedback: ServerFeedback,
    val onLoadMore: () -> Unit,
    val onRetry: () -> Unit,
)

class WantedFilterModel(
    val state: WantedState?,
    val label: String,
    val count: Int,
    val isSelected: Boolean,
    val onSelect: () -> Unit,
)

/** One wanted version of a movie. */
class WantedItemModel(
    val key: WantedKey,
    val title: String,
    val year: Int?,
    val status: WantedStatus,
    /** Like "Not found yet" and "Next search tomorrow at 6:00". */
    val details: List<String>,
    /** The most useful one first. */
    val actions: List<WantedAction>,
    val isBusy: Boolean,
    private val runner: WantedActions,
) {
    val metadataId: MetadataId get() = key.metadataId

    fun run(action: WantedAction) = runner.run(action, key, title, status)

    fun chooseFile(file: MediaLinkId) = runner.chooseFile(key, file)
}

/** The movies that the server looks for, and what it has found. */
@SingleIn(AppScope::class)
@Inject
class WantedListPresenter(
    private val client: AnyStreamClient,
) : Presenter<WantedListProps, WantedListModel> {
    @Composable
    override fun model(props: WantedListProps): WantedListModel {
        val scope = rememberCoroutineScope()
        var filter by remember { mutableStateOf<WantedState?>(FILTER_ORDER.first()) }
        var counts by remember { mutableStateOf(emptyList<WantedCount>()) }
        // It starts with the first list that has something, as the one of all movies mostly has complete ones.
        var isFilterFinal by remember { mutableStateOf(false) }
        val present = key(filter) { rememberPage(filter) { counts = it } }
        // It belongs to the movies and not to the filter, which can change while something runs.
        val current by rememberUpdatedState(present)
        val runner = remember { WantedActions(client, scope) { current.refresh() } }
        LaunchedEffect(present) {
            launch {
                while (true) {
                    present.refresh()
                    delay(REFRESH_INTERVAL)
                }
            }
            // The first one only says that it listens.
            client.acquisitions.changes
                .drop(1)
                .collect { present.refresh() }
        }
        val page by present.pager.state.collectAsState()
        // What nobody waits for is in the library.
        val total = counts.filter { it.state != WantedState.NOT_MONITORED }.sumOf { it.count }
        val shown = counts
            .filter { it.state?.filterLabel != null && it.count > 0 }
            .sortedBy { FILTER_ORDER.indexOf(it.state) }
        LaunchedEffect(present.isLoaded) {
            if (!present.isLoaded || isFilterFinal) return@LaunchedEffect
            filter = shown.firstOrNull()?.state
            isFilterFinal = true
        }

        fun choose(state: WantedState?) {
            isFilterFinal = true
            filter = state
        }
        return WantedListModel(
            items = if (present.isLoaded && isFilterFinal) page.items.filter(::isShown).map { it.toModel(runner) } else null,
            filters = if (shown.isEmpty() && (filter == null || !isFilterFinal)) {
                emptyList()
            } else {
                // One that has become empty stays until another one is chosen.
                val gone = filter.takeIf { chosen -> chosen != null && shown.none { it.state == chosen } }?.let { WantedCount(it, 0) }
                (shown + listOfNotNull(gone)).sortedBy { FILTER_ORDER.indexOf(it.state) }.map { entry ->
                    WantedFilterModel(entry.state, entry.state?.filterLabel.orEmpty(), entry.count, filter == entry.state) {
                        choose(entry.state)
                    }
                } + WantedFilterModel(null, "All", total, filter == null) { choose(null) }
            },
            hasMore = page.hasMore,
            isLoading = page.loading,
            hasFailed = page.failed,
            feedback = runner.feedback,
            onLoadMore = { if (!page.loading) scope.launch { present.pager.loadMore() } },
            onRetry = { scope.launch { present.refresh() } },
        )
    }

    private fun isShown(item: WantedListItem): Boolean = item.version.status?.state != WantedState.NOT_MONITORED

    @Composable
    private fun rememberPage(
        filter: WantedState?,
        onCounts: (List<WantedCount>) -> Unit,
    ): WantedPage =
        remember {
            WantedPage(
                CursorPager { cursor ->
                    val answer = client.acquisitions.getWantedList(filter, cursor)
                    onCounts(answer.counts)
                    CursorPage(answer.items, answer.nextCursor)
                },
            )
        }

    private fun WantedListItem.toModel(runner: WantedActions): WantedItemModel {
        // Only new versions have none, and these are stored.
        val key = WantedKey(checkNotNull(version.id), metadataId)
        val status = version.status ?: WantedStatus(state = null)
        return WantedItemModel(
            key = key,
            title = title,
            year = year,
            status = status,
            details = listOfNotNull(version.label) + status.details(version.managedBy),
            actions = status.actions,
            isBusy = key in runner.busy,
            runner = runner,
        )
    }

    private companion object {
        /** What needs a person or can be decided comes first. */
        val FILTER_ORDER = listOf(
            WantedState.MISSING,
            WantedState.SUGGESTED,
            WantedState.WAITING,
            WantedState.NOT_RELEASED,
            WantedState.NO_DATE,
            WantedState.UPGRADE_POSSIBLE,
            WantedState.FILE_GONE,
            WantedState.FILE_UNCLEAR,
            WantedState.MANAGED_ELSEWHERE,
        )
    }
}

private class WantedPage(
    val pager: CursorPager<WantedListItem, String>,
) {
    var isLoaded by mutableStateOf(false)
        private set

    suspend fun refresh() {
        pager.refresh()
        if (!pager.state.value.failed) isLoaded = true
    }
}
