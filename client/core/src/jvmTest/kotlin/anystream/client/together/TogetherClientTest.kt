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
package anystream.client.together

import anystream.client.PlayerTracks
import anystream.client.SessionManager
import anystream.client.api.AnyStreamApiCore
import anystream.client.api.InMemoryDataStore
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.GroupMember
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.DefaultWebSocketServerSession
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import io.ktor.server.websocket.WebSockets as ServerWebSockets

private val FILE = MediaLinkId("file")
private val NEXT_FILE = MediaLinkId("next")
private val GROUP = WatchGroupId("0a1b2c3d4e")

private fun group(
    file: MediaLinkId = FILE,
    revision: Int = 1,
    isPlaying: Boolean = false,
) = WatchGroup(
    id = GROUP,
    metadataId = MetadataId("movie"),
    mediaLinkId = file,
    title = "Movie",
    revision = revision,
    position = 5.minutes,
    time = 0,
    isPlaying = isPlaying,
    isMoving = isPlaying,
    members = listOf(GroupMember("Anna", isYou = true)),
)

/** Always at the same position, and tells what it was asked for. */
private class FakePlayer(
    override var mediaLinkId: MediaLinkId? = FILE,
) : ConnectedPlayer {
    val calls = Channel<String>(Channel.UNLIMITED)
    override val title = "Movie"
    override val subtitle = null
    override val tracks = PlayerTracks.State()
    override val volume = 0.5f
    override val speed = 1f
    override val sessionToken = "session"
    override val playingChanges = MutableStateFlow(true)
    override val userSeeks = MutableSharedFlow<Duration>()
    var position = ZERO
    val speedFactor = MutableStateFlow(1f)

    override fun read() = PlayerReading(position, 100.minutes, playingChanges.value, isReady = true)

    override fun play() {
        calls.trySend("play")
        playingChanges.value = true
    }

    override fun pause() {
        calls.trySend("pause")
        playingChanges.value = false
    }

    override fun stop() {
        calls.trySend("stop")
    }

    override fun seekTo(position: Duration) {
        this.position = position
        calls.trySend("seek $position")
    }

    override fun seekByUser(position: Duration) {
        this.position = position
        calls.trySend("user seek $position")
    }

    override fun setSpeed(speed: Float) = Unit

    override fun adjustSpeed(factor: Float) {
        speedFactor.value = factor
    }

    override fun selectAudio(index: Int) = Unit

    override fun selectSubtitles(id: String?) = Unit

    override fun setVolume(volume: Float) = Unit
}

private class Connection(
    val requests: Channel<DeviceRequest>,
    private val socket: DefaultWebSocketServerSession,
) {
    suspend fun send(event: DeviceEvent) = socket.send(json.encodeToString(event))

    suspend fun send(group: WatchGroup?) = send(DeviceEvent.GroupChanged(group))

    suspend inline fun <reified T : DeviceRequest> await(crossinline matches: (T) -> Boolean = { true }): T {
        while (true) (requests.receive() as? T)?.takeIf { matches(it) }?.let { return it }
    }

    suspend fun drop() = socket.close()
}

/** The test is the server, which has a fixed time. */
private fun withTogether(
    sessions: SessionManager = SessionManager(InMemoryDataStore()),
    block: suspend CoroutineScope.(TogetherClient, connections: Channel<Connection>) -> Unit,
) = testApplication {
    val connections = Channel<Connection>(Channel.UNLIMITED)
    application {
        install(ServerWebSockets)
        routing {
            webSocket("/api/ws/devices") {
                (incoming.receive() as Frame.Text).readText() shouldBe "token"
                val connection = Connection(Channel(Channel.UNLIMITED), this)
                for (frame in incoming) {
                    val request = json.decodeFromString<DeviceRequest>((frame as Frame.Text).readText())
                    when (request) {
                        is DeviceRequest.Hello -> connections.send(connection)
                        is DeviceRequest.Ping -> connection.send(DeviceEvent.Pong(request.time, 0))
                        else -> connection.requests.send(request)
                    }
                }
            }
        }
    }
    sessions.writeToken("token")
    val core = AnyStreamApiCore("http://localhost", createClient { install(WebSockets) }, sessions)
    // Like the main thread.
    val scope = CoroutineScope(Dispatchers.Default.limitedParallelism(1) + Job())
    try {
        withTimeout(20_000) {
            val together = TogetherClient(core)
            scope.launch { together.stayConnected() }
            scope.block(together, connections)
        }
    } finally {
        scope.cancel()
        core.http.close()
        core.scope.cancel()
    }
}

class TogetherClientTest :
    FunSpec({
        test("another device controls the player, which tells what it does") {
            withTogether { together, connections ->
                val player = FakePlayer()
                launch { together.connectPlayer(player) }
                val server = connections.receive()
                server.send(DeviceEvent.DevicesChanged(listOf(RemoteDevice(DeviceId("tv"), "TV"))))
                val sent = server.await<DeviceRequest.UpdatePlayer>()
                sent.token shouldBe "session"
                sent.player?.mediaLinkId shouldBe FILE
                together.devices
                    .first { it.devices.isNotEmpty() }
                    .devices
                    .single()
                    .name shouldBe "TV"

                server.send(DeviceEvent.Command(PlayerCommand.Pause))
                player.calls.receive() shouldBe "pause"
                server.await<DeviceRequest.UpdatePlayer> { it.player?.isPlaying == false }
                server.send(DeviceEvent.Command(PlayerCommand.Seek(500.minutes)))
                player.calls.receive() shouldBe "user seek 1h 40m"
                server.send(DeviceEvent.Command(PlayerCommand.Stop))
                player.calls.receive() shouldBe "stop"
            }
        }

        test("a title from another device starts at its position once the player is ready") {
            withTogether { together, connections ->
                val server = connections.receive()
                server.send(DeviceEvent.Command(PlayerCommand.Open(FILE, 7.minutes)))
                val request = together.openRequest.filterNotNull().first()
                request.mediaLinkId shouldBe FILE
                val player = FakePlayer()
                launch { together.connectPlayer(player) }
                together.finishOpening(request)
                player.calls.receive() shouldBe "user seek 7m"
                player.calls.receive() shouldBe "play"
                together.openRequest.value.shouldBeNull()
            }
        }

        test("the player follows the group, and the user acts for it") {
            withTogether { together, connections ->
                val player = FakePlayer()
                launch { together.connectPlayer(player) }
                val server = connections.receive()
                server.send(group())
                player.calls.receive() shouldBe "pause"
                player.calls.receive() shouldBe "seek 5m"
                server.await<DeviceRequest.ReportReady>() shouldBe DeviceRequest.ReportReady(1, isReady = true)

                player.userSeeks.emit(9.minutes)
                server.await<DeviceRequest.ControlGroup>().command shouldBe PlayerCommand.Seek(9.minutes)

                // The next episode is for everybody.
                player.mediaLinkId = NEXT_FILE
                server.await<DeviceRequest.ControlGroup>().command shouldBe PlayerCommand.Open(NEXT_FILE)
                server.send(group(NEXT_FILE, revision = 2))
                together.group.first { it?.mediaLinkId == NEXT_FILE }
            }
        }

        test("closing the player leaves the group, which isn't opened again") {
            withTogether { together, connections ->
                val player = FakePlayer()
                val job = launch { together.connectPlayer(player) }
                val server = connections.receive()
                server.send(group())
                together.finishOpening(together.openRequest.filterNotNull().first())
                server.await<DeviceRequest.ReportReady>()
                job.cancelAndJoin()
                server.await<DeviceRequest.UpdatePlayer> { it.player == null }
                server.await<DeviceRequest.LeaveGroup>().id shouldBe GROUP
                together.group.value.shouldBeNull()

                // As if the server never got it.
                server.drop()
                val next = connections.receive()
                next.send(group())
                next.await<DeviceRequest.LeaveGroup>().id shouldBe GROUP
                together.group.value.shouldBeNull()
                together.openRequest.value.shouldBeNull()
            }
        }

        test("a new player for something else doesn't take the group along") {
            withTogether { together, connections ->
                val server = connections.receive()
                server.send(group())
                together.group.first { it != null }
                launch { together.connectPlayer(FakePlayer(mediaLinkId = null).also { launch { it.openLater() } }) }
                server.await<DeviceRequest.LeaveGroup>().id shouldBe GROUP
            }
        }

        test("another profile of the device isn't in the group") {
            val sessions = SessionManager(InMemoryDataStore()).apply { writeUser(UserPublic(UserId("anna"), "anna", "Anna")) }
            withTogether(sessions) { together, connections ->
                connections.receive().send(group())
                together.group.first { it != null }
                sessions.replace("token", UserPublic(UserId("child"), "child", "Child"), emptySet())
                together.group.first { it == null }
                together.openRequest.value.shouldBeNull()
            }
        }

        test("an invitation from a link waits for the connection, and joining is up to the user") {
            withTogether { together, connections ->
                together.askToJoin(GROUP)
                val server = connections.receive()
                server.send(DeviceEvent.GroupChanged(null))
                together.isConnected.first { it }
                delay(200.milliseconds)
                together.group.value.shouldBeNull()
                together.invitation.value?.groupId shouldBe GROUP
                together.joinGroup(GROUP)
                server.await<DeviceRequest.JoinGroup>().id shouldBe GROUP
                together.invitation.value.shouldBeNull()
            }
        }

        test("an invitation that can't be accepted without a connection stays") {
            withTogether { together, connections ->
                together.askToJoin(GROUP)
                together.joinGroup(GROUP)
                together.invitation.value?.groupId shouldBe GROUP
                val server = connections.receive()
                server.send(DeviceEvent.GroupChanged(null))
                together.isConnected.first { it }
                together.joinGroup(GROUP)
                server.await<DeviceRequest.JoinGroup>().id shouldBe GROUP
                together.invitation.value.shouldBeNull()
            }
        }

        test("the player has its normal speed again when the connection is lost") {
            withTogether { together, connections ->
                val player = FakePlayer()
                launch { together.connectPlayer(player) }
                val server = connections.receive()
                server.send(group(isPlaying = true))
                // It stands still, so it falls behind the group.
                player.speedFactor.first { it != 1f }
                server.drop()
                together.isConnected.first { !it }
                player.speedFactor.first { it == 1f }
                together.isConnected.value shouldBe false
            }
        }

        test("the group is gone after the server has restarted, the player goes on") {
            withTogether { together, connections ->
                val player = FakePlayer()
                launch { together.connectPlayer(player) }
                val server = connections.receive()
                server.send(group())
                together.group.first { it != null }
                server.drop()
                val notices = Channel<String>(Channel.UNLIMITED)
                launch { together.notices.collect(notices::send) }
                connections.receive().send(DeviceEvent.GroupChanged(null))
                notices.receive() shouldBe "The group has ended"
                together.group.value.shouldBeNull()
                player.mediaLinkId shouldNotBe null
            }
        }
    })

private suspend fun FakePlayer.openLater() {
    delay(1.seconds)
    mediaLinkId = NEXT_FILE
}
