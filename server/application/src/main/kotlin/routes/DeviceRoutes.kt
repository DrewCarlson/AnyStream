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
package anystream.routes

import anystream.data.UserSession
import anystream.di.ServerScope
import anystream.json
import anystream.models.Permission
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceRequest
import anystream.service.devices.DeviceHub
import anystream.util.clientDevice
import anystream.util.withUserSession
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.routing.Route
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.CloseReason
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlin.time.Duration.Companion.seconds

private val HELLO_TIMEOUT = 30.seconds
private const val MAX_ID_LENGTH = 64

/** Enough for files with hundreds of subtitles. */
private const val MAX_MESSAGE_BYTES = 256 * 1024L

/** Every open app of a user stays connected here, see [DeviceRequest] and [DeviceEvent]. */
@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class DeviceRoutes(
    private val hub: DeviceHub,
) : RoutingController {
    override fun init(parent: Route) {
        parent.webSocket("/ws/devices") {
            maxFrameSize = MAX_MESSAGE_BYTES
            withUserSession { serveDevice(it) }
        }
    }

    private suspend fun DefaultWebSocketServerSession.serveDevice(session: UserSession) {
        if (!Permission.check(Permission.ViewCollection, session.permissions)) {
            return close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Not allowed"))
        }
        val hello = withTimeoutOrNull(HELLO_TIMEOUT) { incoming.receiveCatching().getOrNull() }
        val id = (hello?.toRequest() as? DeviceRequest.Hello)?.id?.takeIf { it.value.length in 1..MAX_ID_LENGTH }
            ?: return close(CloseReason(CloseReason.Codes.CANNOT_ACCEPT, "Unknown device"))
        val info = call.clientDevice()
        val device = hub.connect(session, id, name = info?.name ?: "Unknown device", client = info?.client)
        try {
            coroutineScope {
                val sender = launch {
                    for (event in device.events) send(Frame.Text(json.encodeToString<DeviceEvent>(event)))
                    // Another connection has replaced it, or it is too slow.
                    close(CloseReason(CloseReason.Codes.TRY_AGAIN_LATER, "Connect again"))
                }
                for (frame in incoming) frame.toRequest()?.let { hub.handle(device, it) }
                sender.cancel()
            }
        } finally {
            withContext(NonCancellable) { hub.disconnect(device) }
        }
    }

    /** Null for messages of newer apps. */
    private fun Frame.toRequest(): DeviceRequest? =
        try {
            (this as? Frame.Text)?.let { json.decodeFromString<DeviceRequest>(it.readText()) }
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
}
