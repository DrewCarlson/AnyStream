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

fun Notification.changesActivity(): Boolean =
    this is Notification.FolderActivity ||
        this is Notification.OperationStarted || this is Notification.OperationCompleted ||
        this is Notification.MediaChanged || this is Notification.ItemChanged || this is Notification.SessionReady

@Composable
fun <T, C> rememberActivityPager(
    vararg keys: Any?,
    fetch: suspend (C?) -> CursorPage<T, C>,
): CursorPager<T, C> {
    val client = LocalAnyStreamClient.current
    val pager = remember(client, *keys) { CursorPager(fetch) }
    LaunchedEffect(pager) {
        client.notifications.notifications
            .onSubscription { pager.refresh() }
            .filter { it.changesActivity() }
            .conflate()
            .collect {
                pager.refresh()
                delay(500)
            }
    }
    return pager
}

@Composable
fun <T, C> PageControls(
    pager: CursorPager<T, C>,
    state: PagingState<T>,
) {
    val scope = rememberCoroutineScope()
    Div({ classes("as-activity-toolbar") }) {
        if (state.loading) Text("Loading…")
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
