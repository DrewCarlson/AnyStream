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
package anystream.integration

import anystream.db.MediaLinkDao
import anystream.db.TestLibrary
import anystream.json
import anystream.models.ContentAccess
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.api.DeviceEvent
import anystream.models.api.DeviceId
import anystream.models.api.DeviceRequest
import anystream.models.api.PlayerCommand
import anystream.models.api.RemotePlayer
import anystream.models.api.WatchGroup
import anystream.models.api.WatchGroupId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.plugins.websocket.DefaultClientWebSocketSession
import io.ktor.client.plugins.websocket.WebSockets
import io.ktor.client.plugins.websocket.webSocketSession
import io.ktor.client.request.header
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.websocket.Frame
import io.ktor.websocket.close
import io.ktor.websocket.readText
import io.ktor.websocket.send
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private class TestDevice(
    val socket: DefaultClientWebSocketSession,
) {
    suspend fun send(request: DeviceRequest) = socket.send(json.encodeToString(request))

    /** Skips everything else that is sent before. */
    suspend inline fun <reified T : DeviceEvent> await(crossinline matches: (T) -> Boolean = { true }): T =
        withTimeout(15.seconds) {
            socket.incoming
                .receiveAsFlow()
                .map { json.decodeFromString<DeviceEvent>((it as Frame.Text).readText()) }
                .filterIsInstance<T>()
                .first { matches(it) }
        }

    suspend fun awaitGroup(matches: (WatchGroup) -> Boolean = { true }): WatchGroup =
        await<DeviceEvent.GroupChanged> { event -> event.group?.let(matches) == true }.group!!

    suspend fun isClosed(): Boolean =
        withTimeoutOrNull(15.seconds) {
            while (socket.incoming.receiveCatching().isSuccess) {}
            true
        } == true

    suspend fun report(
        revision: Int,
        isReady: Boolean = true,
    ) = send(DeviceRequest.ReportReady(revision, isReady))
}

private suspend fun IntegrationTestScope.connect(
    session: String,
    id: String,
    name: String = id,
): TestDevice {
    val socket = app.createClient { install(WebSockets) }.webSocketSession("/api/ws/devices") {
        header("as-device", name)
        header("as-client", "Test")
    }
    socket.send(session)
    return TestDevice(socket).apply {
        send(DeviceRequest.Hello(DeviceId(id)))
        await<DeviceEvent.DevicesChanged>()
    }
}

private suspend fun IntegrationTestScope.fileOf(id: String): MediaLinkId =
    MediaLinkDao(db).findByMetadataId(MetadataId(id), ContentAccess.All).first().id

private suspend fun IntegrationTestScope.changeAccess(
    admin: String,
    session: String,
    access: ContentAccess,
): HttpResponse =
    client.put("/api/users/${currentUserId(session)}/access") {
        withSession(admin)
        contentType(ContentType.Application.Json)
        setBody(json.encodeToString(access))
    }

private fun player(file: MediaLinkId) =
    RemotePlayer(file, "Movie", position = 5.minutes, duration = 100.minutes, isPlaying = true, volume = 0.5f)

class DevicesIntegrationTest :
    FunSpec({
        test("the devices of a user see and control each other, nobody else does") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val file = fileOf("movie")
                val anna = signupInvited(admin, "anna", ContentAccess.All)
                val tv = connect(anna, "tv", "Living room")
                val phone = connect(anna, "phone")
                // The same id doesn't make it the same device.
                val stranger = connect(signupInvited(admin, "bert", ContentAccess.All), "phone")

                tv.send(DeviceRequest.UpdatePlayer(player(file)))
                val seen = phone.await<DeviceEvent.DevicesChanged> { event -> event.devices.any { it.player != null } }.devices.single()
                seen.name shouldBe "Living room"
                seen.client shouldBe "Test"
                seen.player shouldBe player(file)

                stranger.send(DeviceRequest.Control(DeviceId("tv"), PlayerCommand.Stop))
                stranger.await<DeviceEvent.Notice>()
                phone.send(DeviceRequest.Control(DeviceId("tv"), PlayerCommand.Seek(9.minutes)))
                phone.send(DeviceRequest.Control(DeviceId("tv"), PlayerCommand.Open(file, 1.minutes)))
                tv.await<DeviceEvent.Command>().command shouldBe PlayerCommand.Seek(9.minutes)
                tv.await<DeviceEvent.Command>().command shouldBe PlayerCommand.Open(file, 1.minutes)

                tv.socket.close()
                phone.await<DeviceEvent.DevicesChanged> { it.devices.isEmpty() }
            }
        }

        test("without a session or the permission to watch there is no connection") {
            integrationTest {
                val admin = signupAdmin()
                val downloader = signup("downloader", createInvite(admin, ContentAccess.All, Permission.ManageTorrents))
                listOf("unknown", downloader).forEach { session ->
                    val socket = app.createClient { install(WebSockets) }.webSocketSession("/api/ws/devices")
                    socket.send(session)
                    TestDevice(socket).run {
                        runCatching { send(DeviceRequest.Hello(DeviceId("phone"))) }
                        isClosed() shouldBe true
                    }
                }
            }
        }

        test("messages of newer apps are ignored, and an app that connects again replaces its connection") {
            integrationTest {
                val admin = signupAdmin()
                val first = connect(admin, "phone")
                listOf("nonsense", "{}", """{"type":"dance","partner":"tv"}""", """{"type":"ping"}""").forEach { first.socket.send(it) }
                first.send(DeviceRequest.Ping(7))
                first.await<DeviceEvent.Pong>().time shouldBe 7

                val second = connect(admin, "phone")
                first.isClosed() shouldBe true
                second.send(DeviceRequest.Ping(8))
                second.await<DeviceEvent.Pong>().time shouldBe 8
                val other = connect(admin, "tv")
                second.await<DeviceEvent.DevicesChanged> { it.devices.size == 1 }
                // The end of the first connection didn't remove the second one.
                other.send(DeviceRequest.Control(DeviceId("phone"), PlayerCommand.Pause))
                second.await<DeviceEvent.Command>().command shouldBe PlayerCommand.Pause
            }
        }

        test("a group plays, pauses and seeks together, and waits for those who load") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val file = fileOf("movie")
                val anna = connect(signupInvited(admin, "anna", ContentAccess.All), "a")
                val ben = connect(signupInvited(admin, "bert", ContentAccess.All), "b")

                anna.send(DeviceRequest.CreateGroup(file, 10.minutes))
                val created = anna.awaitGroup()
                created.position shouldBe 10.minutes
                created.isMoving shouldBe false
                anna.report(1)
                anna.awaitGroup { it.isMoving }
                ben.send(DeviceRequest.JoinGroup(created.id))
                val joined = ben.awaitGroup()
                joined.isMoving shouldBe true
                joined.mediaLinkId shouldBe file
                joined.members.map { it.name to it.isYou } shouldContainExactly listOf("anna" to false, "bert" to true)
                anna.await<DeviceEvent.Notice>().text shouldBe "bert joined"
                ben.report(1)
                ben.awaitGroup { group -> group.members.all { it.isReady } }

                ben.report(1, isReady = false)
                val waiting = anna.awaitGroup { !it.isMoving }
                waiting.waitingFor.map { it.name } shouldContainExactly listOf("bert")
                waiting.isPlaying shouldBe true
                ben.report(1)
                anna.awaitGroup { it.isMoving }

                ben.send(DeviceRequest.ControlGroup(PlayerCommand.Seek(65.minutes)))
                anna.await<DeviceEvent.Notice>().text shouldBe "bert skipped to 1:05:00"
                val sought = ben.awaitGroup { it.revision == 2 }
                sought.position shouldBe 65.minutes
                sought.isMoving shouldBe false
                listOf(anna, ben).forEach { it.report(2) }
                anna.awaitGroup { it.isMoving }

                anna.send(DeviceRequest.ControlGroup(PlayerCommand.Pause))
                ben.await<DeviceEvent.Notice>().text shouldBe "anna paused"
                anna.awaitGroup { !it.isPlaying }
                // They were only for the player of the user itself.
                anna.send(DeviceRequest.ControlGroup(PlayerCommand.SetVolume(0f)))
                anna.send(DeviceRequest.ControlGroup(PlayerCommand.Seek((-5).seconds)))
                anna.send(DeviceRequest.ControlGroup(PlayerCommand.Play))
                anna.awaitGroup { it.isPlaying }.revision shouldBe 2
            }
        }

        test("the group goes on without the one who made it, and after lost connections") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val annaSession = signupInvited(admin, "anna", ContentAccess.All)
                val anna = connect(annaSession, "a")
                val ben = connect(signupInvited(admin, "bert", ContentAccess.All), "b")
                anna.send(DeviceRequest.CreateGroup(fileOf("movie"), 1.minutes))
                val id = anna.awaitGroup().id
                anna.report(1)
                ben.send(DeviceRequest.JoinGroup(id))
                ben.report(1)
                ben.awaitGroup { group -> group.isMoving && group.members.all { it.isReady } }

                anna.socket.close()
                ben.awaitGroup { group -> group.members.any { !it.isConnected } }.isMoving shouldBe true
                val back = connect(annaSession, "a")
                back.send(DeviceRequest.JoinGroup(id))
                back.awaitGroup().members.map { it.isConnected } shouldContainExactly listOf(true, true)

                back.send(DeviceRequest.LeaveGroup(id))
                back.await<DeviceEvent.GroupChanged> { it.group == null }.message.shouldBeNull()
                ben.await<DeviceEvent.Notice> { it.text == "anna left" }
                ben.send(DeviceRequest.ControlGroup(PlayerCommand.Pause))
                ben.awaitGroup { !it.isPlaying }.members.map { it.name } shouldContainExactly listOf("bert")

                ben.send(DeviceRequest.LeaveGroup(id))
                ben.await<DeviceEvent.GroupChanged> { it.group == null }
                ben.send(DeviceRequest.JoinGroup(id))
                ben.await<DeviceEvent.GroupChanged> { it.group == null }.message.shouldNotBeNull()
            }
        }

        test("only those who can see the title are invited, join and stay") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addMovie("adult", minAge = 18)
                library.addMovie("family", minAge = 6)
                val anna = connect(signupInvited(admin, "anna", ContentAccess.All), "a")
                val benSession = signupInvited(admin, "bert", ContentAccess.All)
                val ben = connect(benSession, "b")
                val childSession = signupInvited(admin, "child", ContentAccess(maxAge = 12))
                val child = connect(childSession, "c")

                child.send(DeviceRequest.CreateGroup(fileOf("adult")))
                child.await<DeviceEvent.GroupChanged> { it.message != null }.group.shouldBeNull()

                anna.send(DeviceRequest.CreateGroup(fileOf("adult")))
                val id = anna.awaitGroup().id
                anna.send(DeviceRequest.FindUsers)
                anna.await<DeviceEvent.UsersFound>().users.map { it.name } shouldContainExactly listOf("bert")
                anna.send(DeviceRequest.Invite(currentUserId(childSession)))
                anna.await<DeviceEvent.Notice>()
                anna.send(DeviceRequest.Invite(currentUserId(benSession)))
                val invitation = ben.await<DeviceEvent.Invited>().invitation
                invitation.groupId shouldBe id
                invitation.from shouldBe "anna"
                invitation.title shouldBe "adult"

                child.send(DeviceRequest.JoinGroup(id))
                val refused = child.await<DeviceEvent.GroupChanged> { it.message != null }
                refused.message!! shouldNotContain "adult"
                child.send(DeviceRequest.JoinGroup(WatchGroupId("unknown")))
                // It doesn't tell whether the group exists.
                child.await<DeviceEvent.GroupChanged> { it.message != null } shouldBe refused

                // Everybody can come along to this.
                ben.send(DeviceRequest.JoinGroup(id))
                ben.awaitGroup()
                ben.send(DeviceRequest.ControlGroup(PlayerCommand.Open(fileOf("family"))))
                anna.awaitGroup { it.title == "family" }.revision shouldBe 2
                child.send(DeviceRequest.JoinGroup(id))
                child.awaitGroup()
                // But not to this.
                anna.send(DeviceRequest.ControlGroup(PlayerCommand.Open(fileOf("adult"))))
                child.await<DeviceEvent.GroupChanged> { it.group == null }.message.shouldNotBeNull() shouldNotContain "adult"
                ben.awaitGroup { it.title == "adult" }.members.map { it.name } shouldContainExactly listOf("anna", "bert")

                changeAccess(admin, benSession, ContentAccess(maxAge = 12)).status shouldBe HttpStatusCode.OK
                ben.await<DeviceEvent.GroupChanged> { it.group == null }.message.shouldNotBeNull()
                anna.awaitGroup { it.members.size == 1 }
            }
        }

        test("those who watched together before are the first who can be invited") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).addMovie("movie")
                val file = fileOf("movie")
                val (anna, _, carl, dora) = listOf("anna", "bert", "carl", "dora").map { name ->
                    connect(signupInvited(admin, name, ContentAccess.All), name)
                }

                suspend fun findUsers(): List<String> {
                    anna.send(DeviceRequest.FindUsers)
                    return anna.await<DeviceEvent.UsersFound>().users.map { it.name }
                }
                anna.send(DeviceRequest.CreateGroup(file))
                val id = anna.awaitGroup().id
                findUsers() shouldContainExactly listOf("bert", "carl", "dora")
                listOf(carl, dora).forEach { device ->
                    device.send(DeviceRequest.JoinGroup(id))
                    anna.awaitGroup { it.members.size == 2 }
                    device.send(DeviceRequest.LeaveGroup(id))
                    anna.awaitGroup { it.members.size == 1 }
                }
                findUsers() shouldContainExactly listOf("dora", "carl", "bert")
            }
        }

        test("only another group or title ends the membership in a group") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val movie = library.addMovie("movie")
                val file = fileOf("movie")
                val anna = connect(signupInvited(admin, "anna", ContentAccess.All), "a")
                val ben = connect(signupInvited(admin, "bert", ContentAccess.All), "b")
                anna.send(DeviceRequest.CreateGroup(file))
                val first = anna.awaitGroup().id
                anna.send(DeviceRequest.JoinGroup(WatchGroupId("unknown")))
                anna.await<DeviceEvent.Notice>()
                listOf(MediaLinkId("unknown"), library.addExtra(movie)).forEach {
                    anna.send(DeviceRequest.CreateGroup(it))
                    anna.await<DeviceEvent.Notice>()
                }
                anna.send(DeviceRequest.ControlGroup(PlayerCommand.Pause))
                anna.awaitGroup { !it.isPlaying }.id shouldBe first

                ben.send(DeviceRequest.CreateGroup(file))
                val second = ben.awaitGroup().id
                anna.send(DeviceRequest.JoinGroup(second))
                // It isn't told that there is no group in between.
                anna
                    .await<DeviceEvent.GroupChanged> { it.group?.id != first }
                    .group
                    .shouldNotBeNull()
                    .id shouldBe second

                anna.send(DeviceRequest.ControlGroup(PlayerCommand.Open(MediaLinkId("unknown"))))
                anna.await<DeviceEvent.GroupChanged> { it.group == null }.message.shouldNotBeNull()
                ben.await<DeviceEvent.Notice> { it.text == "anna left" }
                ben.send(DeviceRequest.JoinGroup(first))
                ben.await<DeviceEvent.Notice>()
            }
        }

        test("every user gets a file that they can see") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                val movie = library.addMovie("movie", minAge = 6)
                val ownLibrary = library.addDirectory(MediaKind.MOVIE)
                val other = library.addFile(movie, directory = ownLibrary)
                val anna = connect(signupInvited(admin, "anna", ContentAccess.All), "a")
                val access = ContentAccess(setOf(checkNotNull(ownLibrary.libraryId)))
                val ben = connect(signupInvited(admin, "bert", access), "b")
                val file = MediaLinkDao(db).findByMetadataId(movie, ContentAccess.All).first { it.id != other }.id

                anna.send(DeviceRequest.CreateGroup(file))
                val id = anna.awaitGroup().id
                ben.send(DeviceRequest.JoinGroup(id))
                ben.awaitGroup().mediaLinkId shouldBe other
                anna.awaitGroup { it.members.size == 2 }.mediaLinkId shouldBe file

                // Everybody's player goes on to the next episode, which must not start it again and again.
                ben.send(DeviceRequest.ControlGroup(PlayerCommand.Open(other)))
                ben.awaitGroup().revision shouldBe 1
            }
        }

        test("many members that do everything at once end up with the same") {
            integrationTest {
                val admin = signupAdmin()
                TestLibrary(db).run {
                    addMovie("one")
                    addMovie("two")
                }
                val files = listOf(fileOf("one"), fileOf("two"))
                val anna = signupInvited(admin, "anna", ContentAccess.All)
                val devices = (1..6).map { connect(anna, "device-$it") }
                devices.first().send(DeviceRequest.CreateGroup(files.first()))
                val id = devices.first().awaitGroup().id
                devices.drop(1).forEach { it.send(DeviceRequest.JoinGroup(id)) }
                devices.forEach { device -> device.awaitGroup { it.members.size == 6 } }

                coroutineScope {
                    devices.forEachIndexed { index, device ->
                        launch {
                            repeat(10) { round ->
                                val command = when ((index + round) % 4) {
                                    0 -> PlayerCommand.Seek((index * 10 + round).minutes)
                                    1 -> PlayerCommand.Pause
                                    2 -> PlayerCommand.Play
                                    else -> PlayerCommand.Open(files[round % 2])
                                }
                                device.send(DeviceRequest.ControlGroup(command))
                            }
                        }
                    }
                }
                // Everybody reads until nothing comes anymore.
                val last = coroutineScope {
                    devices
                        .map { device ->
                            async {
                                generateSequence { }.fold<Unit, WatchGroup?>(null) { group, _ ->
                                    withTimeoutOrNull(2.seconds) { device.awaitGroup() } ?: return@async group
                                }
                            }
                        }.awaitAll()
                }
                last.map { group -> group?.let { listOf(it.revision, it.title, it.isPlaying, it.position) } }.distinct().size shouldBe 1
                last.first() shouldNotBe null
            }
        }
    })
