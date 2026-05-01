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
package anystream.client.api

import anystream.models.LibraryId
import anystream.models.LifecycleState
import anystream.models.MediaLinkId
import anystream.models.api.ActiveScansView
import anystream.models.api.ActivityEventView
import anystream.models.api.ItemDetailView
import anystream.models.api.ItemListView
import anystream.models.api.ScanDetailView
import anystream.models.api.ScanListView
import anystream.models.api.ScanTasksPageView
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.client.plugins.websocket.receiveDeserialized
import io.ktor.client.plugins.websocket.wss
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.serialization.WebsocketDeserializeException
import io.ktor.websocket.send
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

class ActivityApiClient(
    private val core: AnyStreamApiCore,
) {
    /**
     * Sidebar payload, most-recent active scan per library. An empty list
     * means nothing is scanning right now.
     */
    suspend fun sidebar(): ActiveScansView = core.http.get("/api/activity/sidebar").bodyOrThrow()

    /**
     * Scans tab list. [state] / [libraryId] are optional filters; [before]
     * pages backwards by root job id (descending).
     */
    suspend fun listScans(
        state: String? = null,
        libraryId: LibraryId? = null,
        limit: Int? = null,
        before: Long? = null,
    ): ScanListView =
        core.http
            .get("/api/activity/scans") {
                if (state != null) parameter("state", state)
                if (libraryId != null) parameter("libraryId", libraryId.value)
                if (limit != null) parameter("limit", limit)
                if (before != null) parameter("before", before)
            }.bodyOrThrow()

    suspend fun scanDetail(rootJobId: Long): ScanDetailView = core.http.get("/api/activity/scans/$rootJobId").bodyOrThrow()

    /**
     * Page of descendant tasks for a scan, newest-first. Pass the
     * `nextBefore` from the previous response to fetch the next page;
     * a null `nextBefore` indicates the current page is the last.
     */
    suspend fun scanTasks(
        rootJobId: Long,
        limit: Int? = null,
        before: Long? = null,
    ): ScanTasksPageView =
        core.http
            .get("/api/activity/scans/$rootJobId/tasks") {
                if (limit != null) parameter("limit", limit)
                if (before != null) parameter("before", before)
            }.bodyOrThrow()

    /**
     * Items tab list. Pages by `lifecycle_updated_at` descending; pass
     * [beforeUpdatedAt] to fetch the next page.
     */
    suspend fun listItems(
        libraryId: LibraryId? = null,
        state: LifecycleState? = null,
        limit: Int? = null,
        beforeUpdatedAt: Long? = null,
    ): ItemListView =
        core.http
            .get("/api/activity/items") {
                if (libraryId != null) parameter("libraryId", libraryId.value)
                if (state != null) parameter("state", state.name)
                if (limit != null) parameter("limit", limit)
                if (beforeUpdatedAt != null) parameter("before", beforeUpdatedAt)
            }.bodyOrThrow()

    suspend fun itemDetail(mediaLinkId: MediaLinkId): ItemDetailView =
        core.http.get("/api/activity/items/${mediaLinkId.value}").bodyOrThrow()

    /**
     * Cancel an entire scan: every non-terminal job under the scan root is
     * marked CANCELLED (PENDING immediately, RUNNING via the cooperative
     * `should_cancel` flag).
     */
    suspend fun cancelScan(rootJobId: Long) {
        core.http.post("/api/activity/scans/$rootJobId/cancel").orThrow()
    }

    @OptIn(DelicateCoroutinesApi::class)
    val events: Flow<ActivityEventView> = callbackFlow {
        try {
            core.http.wss(path = "/api/ws/admin/activity") {
                send(core.sessionManager.fetchToken().orEmpty())
                while (!incoming.isClosedForReceive && isActive) {
                    try {
                        trySend(receiveDeserialized<ActivityEventView>())
                    } catch (_: WebsocketDeserializeException) {
                        // skip undecodable frame
                    } catch (_: ClosedReceiveChannelException) {
                        break
                    }
                }
            }
        } catch (_: WebSocketException) {
            // ws closed; flow ends
        }
        awaitClose()
    }
}
