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
