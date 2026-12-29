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
package anystream.routes

import anystream.data.UserSession
import anystream.library.observability.NotificationBus
import anystream.models.*
import anystream.models.api.*
import anystream.util.WebsocketAuthorization
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.plugins.websocket.webSocket
import io.ktor.server.application.install
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

class NotificationsRouteTest :
    FunSpec({
        test("global library and user scopes are filtered according to session permissions") {
            val user = UserId("user")
            val admin = UserSession(user, setOf(Permission.ConfigureSystem))
            val viewer = UserSession(user, setOf(Permission.ViewCollection))
            val anonymousPermissions = UserSession(user, emptySet())
            admin.canReceive(NotificationScope.Global, { ContentAccess.All }) shouldBe true
            viewer.canReceive(NotificationScope.Global, { ContentAccess.All }) shouldBe false
            anonymousPermissions.canReceive(NotificationScope.Library(LibraryId("library")), { ContentAccess.All }) shouldBe false
            viewer.canReceive(NotificationScope.Library(LibraryId("library")), { ContentAccess.All }) shouldBe true
            viewer.canReceive(NotificationScope.Library(LibraryId("library")), { ContentAccess(setOf(LibraryId("other"))) }) shouldBe false
            viewer.canReceive(NotificationScope.User(user), { ContentAccess.All }) shouldBe true
            admin.canReceive(NotificationScope.User(UserId("other")), { ContentAccess.All }) shouldBe false
        }
        test("library activity is only delivered to admins") {
            val viewer = UserSession(UserId("viewer"), setOf(Permission.ViewCollection, Permission.ManageCollection))
            listOf(
                Notification.PreviewsChanged(emptyList()),
                Notification.ItemStatusChanged(
                    ItemSummaryView(
                        MediaLinkId("f"),
                        LibraryId("l"),
                        "Movies",
                        "/m/f.mkv",
                        LifecycleState.FAILED,
                        0,
                        null,
                        null,
                        ItemVerbState.BROKEN,
                    ),
                ),
                Notification.MediaProcessingStarted(MetadataId("m")),
                Notification.MediaProcessingEnded(MetadataId("m")),
            ).forEach { viewer.canReceive(it.scope, { ContentAccess.All }) shouldBe false }
        }
        test("bounded batches drop oldest entries, ask for a resync and drain exactly once") {
            val buffer = NotificationBatchBuffer(3)
            repeat(5) { buffer.add(Notification.ServerLog("INFO", it.toLong(), "$it")) }
            val batch = buffer.drain()!!.notifications
            batch.first() shouldBe Notification.ResyncRequired
            batch.drop(1).map { (it as Notification.ServerLog).message } shouldBe listOf("2", "3", "4")
            buffer.drain() shouldBe null
            buffer.add(Notification.ServerLog("INFO", 6, "6"))
            buffer.drain()!!.notifications.size shouldBe 1
        }
        test("websocket authenticates sends a snapshot batches notifications and filters other users") {
            testApplication {
                val bus = NotificationBus()
                val user = UserId("admin")
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) {
                        extractUserSession { token -> if (token == "valid") UserSession(user, setOf(Permission.ConfigureSystem)) else null }
                    }
                    routing {
                        webSocket(
                            "/notifications",
                        ) { serveNotifications(bus, { ContentAccess.All }) { listOf(MetadataId("processing")) } }
                    }
                }
                val http = createClient { install(ClientWebSockets) }
                withTimeout(5_000) {
                    http.webSocket("/notifications") {
                        send("valid")

                        suspend fun batch() =
                            Json.decodeFromString(NotificationBatch.serializer(), (incoming.receive() as Frame.Text).readText())
                        val snapshot = batch().notifications.single() as Notification.SessionReady
                        snapshot.processingMetadataIds shouldBe listOf(MetadataId("processing"))
                        bus.emit(Notification.SessionReady(UserId("other"), emptyList()))
                        bus.emit(Notification.ServerLog("INFO", 1, "one"))
                        bus.emit(Notification.ServerLog("INFO", 2, "two"))
                        val received = mutableListOf<Notification>()
                        while (received.size < 2) received.addAll(batch().notifications)
                        received.map { (it as Notification.ServerLog).message } shouldBe listOf("one", "two")
                        close()
                    }
                    http.webSocket("/notifications") {
                        send("invalid")
                        closeReason.await()!!.code shouldBe CloseReason.Codes.VIOLATED_POLICY.code
                    }
                }
            }
        }
        test("non-admin websocket gets no global notifications or processing metadata") {
            testApplication {
                val bus = NotificationBus()
                val user = UserId("viewer")
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) { extractUserSession { UserSession(user, setOf(Permission.ViewCollection)) } }
                    routing {
                        webSocket(
                            "/notifications",
                        ) { serveNotifications(bus, { ContentAccess.All }) { error("private snapshot must not be queried") } }
                    }
                }
                withTimeout(5_000) {
                    createClient { install(ClientWebSockets) }.webSocket("/notifications") {
                        send("viewer-token")

                        suspend fun batch() =
                            Json.decodeFromString(NotificationBatch.serializer(), (incoming.receive() as Frame.Text).readText())
                        (batch().notifications.single() as Notification.SessionReady).processingMetadataIds shouldBe emptyList()
                        bus.emit(Notification.ServerLog("INFO", 1, "private"))
                        val own = Notification.SessionReady(user, emptyList())
                        bus.emit(own)
                        batch().notifications shouldBe listOf(own)
                        bus.emit(Notification.PreviewsChanged(emptyList()))
                        bus.emit(Notification.ResyncRequired)
                        batch().notifications shouldBe listOf(Notification.ResyncRequired)
                        close()
                    }
                }
            }
        }
        test("changed downloads are only told to connections that know them, of users who manage them") {
            testApplication {
                val bus = NotificationBus()
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) {
                        extractUserSession { token ->
                            val permission = if (token == "manager") Permission.ManageTorrents else Permission.ViewCollection
                            UserSession(UserId("user"), setOf(permission))
                        }
                    }
                    routing {
                        webSocket("/notifications") {
                            val hasAcquisitions = call.parameters["acquisitions"] == "1"
                            serveNotifications(bus, { ContentAccess.All }, hasAcquisitions = hasAcquisitions) { emptyList() }
                        }
                    }
                }
                val http = createClient { install(ClientWebSockets) }

                suspend fun receive(
                    path: String,
                    token: String,
                ): List<Notification> {
                    val received = mutableListOf<Notification>()
                    http.webSocket(path) {
                        send(token)

                        suspend fun batch() =
                            Json.decodeFromString(NotificationBatch.serializer(), (incoming.receive() as Frame.Text).readText())
                        batch()
                        bus.emit(Notification.AcquisitionsChanged)
                        // Everybody gets this one, so nothing else follows.
                        bus.emit(Notification.ResyncRequired)
                        while (Notification.ResyncRequired !in received) received += batch().notifications
                        close()
                    }
                    return received
                }
                withTimeout(10_000) {
                    receive("/notifications?acquisitions=1", "manager") shouldBe
                        listOf(Notification.AcquisitionsChanged, Notification.ResyncRequired)
                    receive("/notifications", "manager") shouldBe listOf(Notification.ResyncRequired)
                    receive("/notifications?acquisitions=1", "viewer") shouldBe listOf(Notification.ResyncRequired)
                }
            }
        }
        test("changed requests are only told to connections that know them, of their user or of those who manage downloads") {
            testApplication {
                val bus = NotificationBus()
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) {
                        extractUserSession { token ->
                            val permission = if (token == "manager") Permission.ManageTorrents else Permission.ViewCollection
                            UserSession(UserId(token), setOf(permission))
                        }
                    }
                    routing {
                        webSocket("/notifications") {
                            serveNotifications(
                                bus,
                                { ContentAccess.All },
                                hasRequests = call.parameters["requests"] == "1",
                            ) { emptyList() }
                        }
                    }
                }
                val http = createClient { install(ClientWebSockets) }

                suspend fun receive(
                    path: String,
                    user: String,
                ): List<Notification> {
                    val received = mutableListOf<Notification>()
                    http.webSocket(path) {
                        send(user)

                        suspend fun batch() =
                            Json.decodeFromString(NotificationBatch.serializer(), (incoming.receive() as Frame.Text).readText())
                        batch()
                        bus.emit(Notification.RequestsChanged(UserId("lea")))
                        bus.emit(Notification.RequestsToReviewChanged)
                        bus.emit(Notification.ResyncRequired)
                        while (Notification.ResyncRequired !in received) received += batch().notifications
                        close()
                    }
                    return received
                }
                withTimeout(10_000) {
                    receive("/notifications?requests=1", "lea") shouldBe
                        listOf(Notification.RequestsChanged(UserId("lea")), Notification.ResyncRequired)
                    receive("/notifications?requests=1", "tom") shouldBe listOf(Notification.ResyncRequired)
                    receive("/notifications?requests=1", "manager") shouldBe
                        listOf(Notification.RequestsToReviewChanged, Notification.ResyncRequired)
                    listOf("lea", "manager").forEach { receive("/notifications", it) shouldBe listOf(Notification.ResyncRequired) }
                }
            }
        }
        test("changed requests of a household are only told to their user, on connections that know them") {
            testApplication {
                val bus = NotificationBus()
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) {
                        extractUserSession { token -> UserSession(UserId(token), setOf(Permission.Global)) }
                    }
                    routing {
                        webSocket("/notifications") {
                            val hasHousehold = call.parameters["household"] == "1"
                            serveNotifications(bus, { ContentAccess.All }, hasHousehold = hasHousehold) { emptyList() }
                        }
                    }
                }
                val http = createClient { install(ClientWebSockets) }
                val change = Notification.HouseholdRequestsChanged(UserId("lea"))

                suspend fun receive(
                    path: String,
                    user: String,
                ): List<Notification> {
                    val received = mutableListOf<Notification>()
                    http.webSocket(path) {
                        send(user)

                        suspend fun batch() =
                            Json.decodeFromString(NotificationBatch.serializer(), (incoming.receive() as Frame.Text).readText())
                        batch()
                        bus.emit(change)
                        bus.emit(Notification.ResyncRequired)
                        while (Notification.ResyncRequired !in received) received += batch().notifications
                        close()
                    }
                    return received
                }
                withTimeout(10_000) {
                    receive("/notifications?household=1", "lea") shouldBe listOf(change, Notification.ResyncRequired)
                    receive("/notifications?household=1", "tom") shouldBe listOf(Notification.ResyncRequired)
                    receive("/notifications", "lea") shouldBe listOf(Notification.ResyncRequired)
                }
            }
        }

        test("changed settings are only sent to those who ask for it and may configure the server") {
            testApplication {
                val bus = NotificationBus()
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) {
                        extractUserSession { token ->
                            val permission = if (token == "admin") Permission.ConfigureSystem else Permission.ManageCollection
                            UserSession(UserId("user"), setOf(permission))
                        }
                    }
                    routing {
                        webSocket("/notifications") {
                            serveNotifications(
                                bus,
                                { ContentAccess.All },
                                hasSettings = call.parameters["settings"] == "1",
                            ) { emptyList() }
                        }
                    }
                }
                val http = createClient { install(ClientWebSockets) }

                suspend fun receiveNext(
                    path: String,
                    user: String,
                ): List<Notification> {
                    var received = emptyList<Notification>()
                    http.webSocket(path) {
                        send(user)

                        suspend fun batch() =
                            Json
                                .decodeFromString(
                                    NotificationBatch.serializer(),
                                    (incoming.receive() as Frame.Text).readText(),
                                ).notifications
                        batch()
                        bus.emit(Notification.SettingsChanged)
                        bus.emit(Notification.ResyncRequired)
                        received = batch()
                        close()
                    }
                    return received
                }
                withTimeout(10_000) {
                    receiveNext("/notifications?settings=1", "admin") shouldBe
                        listOf(Notification.SettingsChanged, Notification.ResyncRequired)
                    receiveNext("/notifications", "admin") shouldBe listOf(Notification.ResyncRequired)
                    receiveNext("/notifications?settings=1", "manager") shouldBe listOf(Notification.ResyncRequired)
                }
            }
        }
        test("the activity is only sent to connections that ask for it, with what the user may see") {
            testApplication {
                val bus = NotificationBus()
                val permissions = listOf(Permission.ConfigureSystem, Permission.ManageCollection, Permission.ViewCollection)
                val activity = MutableStateFlow(ActivitySnapshot(revision = 1, attentionCount = 2, isPaused = true))
                application {
                    install(ServerWebSockets)
                    install(WebsocketAuthorization) {
                        extractUserSession { token -> UserSession(UserId("user"), setOf(permissions.single { it.toString() == token })) }
                    }
                    routing {
                        webSocket("/notifications") {
                            val requested = activity.takeIf { call.parameters["activity"] == "1" }
                            serveNotifications(bus, { ContentAccess.All }, requested) { emptyList() }
                        }
                    }
                }
                val http = createClient { install(ClientWebSockets) }

                suspend fun connect(
                    path: String,
                    permission: Permission,
                    block: suspend (suspend () -> List<Notification>) -> Unit,
                ) = http.webSocket(path) {
                    send(permission.toString())
                    block {
                        val text = (incoming.receive() as Frame.Text).readText()
                        Json.decodeFromString(NotificationBatch.serializer(), text).notifications
                    }
                    close()
                }

                withTimeout(10_000) {
                    connect("/notifications?activity=1", Permission.ConfigureSystem) { batch ->
                        batch().last() shouldBe Notification.ActivityChanged(activity.value)
                        bus.emit(Notification.PreviewsChanged(emptyList()))
                        activity.value = ActivitySnapshot(revision = 2, attentionCount = 3)
                        batch() shouldBe listOf(Notification.ActivityChanged(activity.value))
                    }
                    connect("/notifications?activity=1", Permission.ManageCollection) { batch ->
                        batch().last() shouldBe Notification.ActivityChanged(activity.value)
                        // Only the pause is different, which this user can't see.
                        activity.value = ActivitySnapshot(revision = 3, attentionCount = 3, isPaused = true)
                        delay(300)
                        activity.value = ActivitySnapshot(revision = 4, attentionCount = 4)
                        batch() shouldBe listOf(Notification.ActivityChanged(activity.value))
                    }
                    connect("/notifications?activity=1", Permission.ViewCollection) { batch ->
                        batch().single().shouldBeInstanceOf<Notification.SessionReady>()
                    }
                    connect("/notifications", Permission.ConfigureSystem) { batch ->
                        batch().single().shouldBeInstanceOf<Notification.SessionReady>()
                        activity.value = ActivitySnapshot(revision = 5)
                        bus.emit(Notification.PreviewsChanged(emptyList()))
                        batch() shouldBe listOf(Notification.PreviewsChanged(emptyList()))
                    }
                }
            }
        }
    })
