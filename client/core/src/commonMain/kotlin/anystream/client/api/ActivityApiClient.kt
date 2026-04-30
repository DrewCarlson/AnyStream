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

import anystream.models.api.ActivityEventView
import io.ktor.client.plugins.websocket.WebSocketException
import io.ktor.client.plugins.websocket.receiveDeserialized
import io.ktor.client.plugins.websocket.wss
import io.ktor.serialization.WebsocketDeserializeException
import io.ktor.websocket.send
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.isActive

class ActivityApiClient(
    private val core: AnyStreamApiCore,
) {
    @OptIn(DelicateCoroutinesApi::class)
    val events: Flow<ActivityEventView> = flow {
        try {
            core.http.wss(path = "/api/ws/admin/activity") {
                send(core.sessionManager.fetchToken().orEmpty())
                while (!incoming.isClosedForReceive && isActive) {
                    try {
                        emit(receiveDeserialized<ActivityEventView>())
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
    }
}
