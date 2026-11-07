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
package anystream.components.activity

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.util.CursorPage
import anystream.client.util.CursorPager
import anystream.client.util.PagingState
import anystream.models.api.Notification
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

@Composable
fun <T, C> rememberActivityPager(
    resource: String,
    vararg keys: Any?,
    libraryId: anystream.models.LibraryId? = null,
    itemFilter: ((anystream.models.api.ItemSummaryView) -> Boolean)? = null,
    fetch: suspend (C?) -> CursorPage<T, C>,
): CursorPager<T, C> {
    val client = LocalAnyStreamClient.current
    var pager by remember(client, resource, *keys) { mutableStateOf(CursorPager(fetch)) }
    LaunchedEffect(client, resource, *keys) {
        client.activityStore.observe(listOf(resource) + keys.toList(), libraryId, fetch, itemFilter) { pager = it }
    }
    return pager
}

@Composable
fun <T, C> PageControls(
    pager: CursorPager<T, C>,
    state: PagingState<T>,
    showLoading: Boolean = true,
) {
    val scope = rememberCoroutineScope()
    Div({ classes("as-activity-toolbar") }) {
        if (state.loading && showLoading) {
            Div({
                classes("spinner-border", "spinner-border-sm")
                attr("role", "status")
                attr("aria-label", "Loading")
            })
        }
        if (state.failed) {
            Text("Could not load records. ")
            Button({
                onClick { scope.launch { pager.refresh() } }
                if (state.loading) disabled()
            }) { Text("Retry") }
        }
        if (state.hasMore) {
            Button({
                onClick { scope.launch { pager.loadMore() } }
                if (state.loading) disabled()
            }) { Text("Load more") }
        }
    }
}
