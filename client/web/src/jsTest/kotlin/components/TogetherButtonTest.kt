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
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.GroupMember
import anystream.models.api.OnlineUser
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.RemotePlayer
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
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
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes

private val FILE = MediaLinkId("file")
private val GROUP = WatchGroup(
    id = WatchGroupId("0a1b2c3d4e"),
    metadataId = MetadataId("movie"),
    mediaLinkId = FILE,
    title = "Movie",
    revision = 1,
    position = 5.minutes,
    time = 0,
    isPlaying = true,
    isMoving = false,
    members = listOf(GroupMember("Anna", isYou = true)),
)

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

    private fun connectWith(
        device: RemoteDevice,
        answer: (DeviceRequest) -> DeviceEvent? = { null },
    ) {
        server.onDevices = {
            incoming.send(Frame.Text(json.encodeToString<DeviceEvent>(DeviceEvent.DevicesChanged(listOf(device)))))
            outgoing.receive() // token
            for (frame in outgoing) {
                if (frame !is Frame.Text) continue
                val request = json.decodeFromString<DeviceRequest>(frame.readText())
                requests += request
                answer(request)?.let { incoming.send(Frame.Text(json.encodeToString(it))) }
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
            waitUntil { requests.size == 3 }
            assertEquals(
                listOf(DeviceRequest.Control(DeviceId("tv"), PlayerCommand.Open(FILE)), DeviceRequest.CreateGroup(FILE)),
                requests.filter { it !is DeviceRequest.Hello },
            )
        }

    @Test
    fun aNewGroupGoesOnToInviteOthers() =
        runTest {
            val names = listOf("Ben", "Carla", "Dana", "Emil", "Finn", "Greta")
            connectWith(RemoteDevice(DeviceId("tv"), "TV")) { request ->
                when (request) {
                    is DeviceRequest.CreateGroup -> DeviceEvent.GroupChanged(GROUP)
                    is DeviceRequest.FindUsers -> DeviceEvent.UsersFound(names.map { OnlineUser(UserId(it), it) })
                    else -> null
                }
            }
            show()
            click("Open")
            click("Start a group")

            fun invites() = root.all("button").mapNotNull { it.textContent }.filter { it.startsWith("Invite ") }
            waitUntil { invites().isNotEmpty() }
            assertEquals("Watching together", document.activeElement?.textContent)
            assertEquals(names.take(4).map { "Invite $it" }, invites())

            val search = root.querySelector("input") as HTMLInputElement
            search.value = " gre"
            search.dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { invites() == listOf("Invite Greta") }
            click("Invite Greta")
            waitUntil { DeviceRequest.Invite(UserId("Greta")) in requests }
            waitUntil { invites() == listOf("Invite GretaInvited") }

            search.value = "Zoe"
            search.dispatchEvent(Event("input", EventInit(bubbles = true)))
            waitUntil { "No one online with this name can watch this." in root.textContent.orEmpty() }
        }

    @Test
    fun itIsToldWhyThereIsNoGroup() =
        runTest {
            connectWith(RemoteDevice(DeviceId("tv"), "TV")) { request ->
                if (request is DeviceRequest.CreateGroup) DeviceEvent.GroupChanged(null, "This title isn't available") else null
            }
            show()
            click("Open")
            click("Start a group")
            waitUntil { "This title isn't available" in root.querySelector("dialog")?.textContent.orEmpty() }
        }
}
