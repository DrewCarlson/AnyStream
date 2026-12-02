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
package anystream.components

import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.together.PlayOffer
import anystream.components.together.TogetherButton
import anystream.models.MediaLinkId
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.settle
import anystream.waitUntil
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import kotlinx.browser.document
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

private val FILE = MediaLinkId("file")

class TogetherButtonTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val scope = CoroutineScope(Dispatchers.Default + Job())
    private val requests = mutableListOf<DeviceRequest>()

    @AfterTest
    fun cleanUp() {
        scope.cancel()
        root.remove()
    }

    private fun show() {
        scope.launch { server.client.together.stayConnected() }
        renderComposable(root) {
            FakeApp(server.client, FakeRouter()) {
                TogetherButton(PlayOffer(FILE)) { _, onClick -> Button({ onClick { onClick() } }) { Text("Open") } }
            }
        }
    }

    private fun connectWith(device: RemoteDevice) {
        server.onDevices = {
            incoming.send(Frame.Text(json.encodeToString<DeviceEvent>(DeviceEvent.DevicesChanged(listOf(device)))))
            outgoing.receive() // token
            for (frame in outgoing) {
                if (frame is Frame.Text) requests += json.decodeFromString<DeviceRequest>(frame.readText())
            }
        }
    }

    private suspend fun click(text: String) {
        fun find() = root.all("button").find { text in it.textContent.orEmpty() || it.getAttribute("aria-label") == text }
        waitUntil { find() != null }
        find()!!.click()
        settle()
    }

    @Test
    fun nothingIsOfferedForAnOlderServer() =
        runTest {
            show()
            settle()
            assertContains(server.requests, "GET /api/ws/devices")
            assertNull(root.querySelector("button"))
        }

    @Test
    fun controlsAnotherDevice() =
        runTest {
            val player = RemotePlayer(FILE, "Movie", position = 5.minutes, duration = 40.minutes, isPlaying = true)
            connectWith(RemoteDevice(DeviceId("tv"), "TV", player = player))
            show()
            click("Open")
            click("Control TV")
            click("Pause")
            click("Stop")
            val commands = requests.filterIsInstance<DeviceRequest.Control>()
            assertEquals(listOf(PlayerCommand.Pause, PlayerCommand.Stop).map { DeviceRequest.Control(DeviceId("tv"), it) }, commands)
        }

    @Test
    fun playsElsewhereOrWithOthers() =
        runTest {
            connectWith(RemoteDevice(DeviceId("tv"), "TV"))
            show()
            click("Open")
            click("Play on TV")
            assertNull(root.querySelector("dialog"))
            click("Open")
            click("Start a group")
            assertNull(root.querySelector("dialog"))
            assertEquals(
                listOf(DeviceRequest.Control(DeviceId("tv"), PlayerCommand.Open(FILE)), DeviceRequest.CreateGroup(FILE)),
                requests.filter { it !is DeviceRequest.Hello },
            )
        }
}
