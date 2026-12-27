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
package anystream.presentation.server

import anystream.client.AnyStreamClient
import anystream.client.json
import anystream.models.api.ActivitySnapshot
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import anystream.presentation.FakeServer
import anystream.presentation.FakeSocket
import io.ktor.websocket.Frame
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.seconds

/** The connection takes real time, so it has to be there before a model is presented. */
internal suspend fun FakeServer.sendActivity(
    client: AnyStreamClient,
    snapshot: ActivitySnapshot,
) {
    val batch = NotificationBatch(listOf(Notification.ActivityChanged(snapshot)))
    sockets["/api/ws/notifications"] = {
        FakeSocket().apply { incoming.trySend(Frame.Text(json.encodeToString(NotificationBatch.serializer(), batch))) }
    }
    client.notifications.start()
    withTimeout(10.seconds) { client.activityStatus.snapshot.first { it != null } }
}
