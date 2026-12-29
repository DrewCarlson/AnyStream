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

import anystream.client.SessionManager
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.Notification
import anystream.models.api.NotificationBatch
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.request.queryString
import io.ktor.server.response.respond
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.ktor.server.websocket.webSocket
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import java.util.concurrent.atomic.AtomicInteger
import io.ktor.client.plugins.websocket.WebSockets as ClientWebSockets
import io.ktor.server.websocket.WebSockets as ServerWebSockets

class NotificationsClientTest :
    FunSpec({
        test("it asks for what older clients can't read") {
            testApplication {
                val queries = Channel<String>(Channel.UNLIMITED)
                application {
                    install(ServerWebSockets)
                    routing {
                        webSocket("/api/ws/notifications") {
                            queries.send(call.request.queryString())
                            for (frame in incoming) { /* wait for the end */ }
                        }
                    }
                }
                val session = SessionManager(InMemoryDataStore()).apply { writeToken("token") }
                val core = AnyStreamApiCore("http://localhost", createClient { install(ClientWebSockets) }, session)
                val client = NotificationsClient(core)
                try {
                    client.start()
                    withTimeout(10_000) { queries.receive() } shouldBe "activity=1&acquisitions=1&settings=1&requests=1&household=1"
                } finally {
                    client.close()
                    core.http.close()
                    core.scope.cancel()
                }
            }
        }
        test("token rotation replaces the socket and stop permits a later restart") {
            testApplication {
                val tokens = Channel<String>(Channel.UNLIMITED)
                application {
                    install(ServerWebSockets)
                    routing {
                        webSocket("/api/ws/notifications") {
                            // Older servers and other clients don't know these messages.
                            listOf("activity", "acquisitions").forEach { call.request.queryParameters[it] shouldBe "1" }
                            val token = (incoming.receive() as Frame.Text).readText()
                            tokens.send(token)
                            send("bad json")
                            send(
                                json.encodeToString(
                                    NotificationBatch.serializer(),
                                    NotificationBatch(
                                        listOf(
                                            Notification.SessionReady(UserId("user"), listOf(MetadataId(token))),
                                        ),
                                    ),
                                ),
                            )
                            for (frame in incoming) { /* wait for token rotation or stop */ }
                        }
                    }
                }
                val session = SessionManager(InMemoryDataStore()).apply { writeToken("first") }
                val core = AnyStreamApiCore("http://localhost", createClient { install(ClientWebSockets) }, session)
                val client = NotificationsClient(core)
                try {
                    withTimeout(10_000) {
                        client.start()
                        tokens.receive() shouldBe "first"
                        client.processing.first { MetadataId("first") in it }
                        session.writeToken("second")
                        tokens.receive() shouldBe "second"
                        client.processing.first { MetadataId("second") in it }
                        client.stop()
                        client.processing.value shouldBe emptySet()
                        delay(1_100)
                        tokens.tryReceive().isFailure shouldBe true
                        client.start()
                        tokens.receive() shouldBe "second"
                        client.processing.first { MetadataId("second") in it }
                    }
                } finally {
                    client.close()
                    core.http.close()
                    core.scope.cancel()
                }
            }
        }
        test("a device that was signed out forgets its session") {
            testApplication {
                application {
                    install(ServerWebSockets)
                    routing {
                        webSocket("/api/ws/notifications") {
                            incoming.receive()
                            close(CloseReason(CloseReason.Codes.VIOLATED_POLICY, "You were signed out"))
                        }
                        get("/api/users/session") { call.respond(HttpStatusCode.Unauthorized) }
                    }
                }
                val session = SessionManager(InMemoryDataStore()).apply { writeToken("token") }
                val core = AnyStreamApiCore("http://localhost", createClient { install(ClientWebSockets) }, session)
                val client = NotificationsClient(core)
                try {
                    client.start()
                    withTimeout(10_000) { session.tokenFlow.first { it == null } }
                } finally {
                    client.close()
                    core.http.close()
                    core.scope.cancel()
                }
            }
        }
        test("disconnect reconnects and replaces stale processing state with the server snapshot") {
            testApplication {
                val connections = AtomicInteger()
                application {
                    install(ServerWebSockets)
                    routing {
                        webSocket("/api/ws/notifications") {
                            incoming.receive()
                            val first = connections.incrementAndGet() == 1
                            val processing = if (first) listOf(MetadataId("old")) else emptyList()
                            send(
                                json.encodeToString(
                                    NotificationBatch.serializer(),
                                    NotificationBatch(
                                        listOf(
                                            Notification.SessionReady(UserId("user"), processing),
                                            Notification.MediaProcessingStarted(MetadataId("live")),
                                            Notification.MediaProcessingEnded(MetadataId("live")),
                                        ),
                                    ),
                                ),
                            )
                            if (first) close() else for (frame in incoming) { }
                        }
                    }
                }
                val session = SessionManager(InMemoryDataStore()).apply { writeToken("token") }
                val core = AnyStreamApiCore("http://localhost", createClient { install(ClientWebSockets) }, session)
                val client = NotificationsClient(core)
                try {
                    coroutineScope {
                        val ready = async(start = CoroutineStart.UNDISPATCHED) {
                            var count = 0
                            withTimeout(10_000) {
                                client.notifications.first { it is Notification.SessionReady && ++count == 2 }
                            }
                        }
                        client.start()
                        ready.await()
                        client.processing.first { it.isEmpty() }
                        connections.get() shouldBe 2
                    }
                } finally {
                    client.close()
                    core.http.close()
                    core.scope.cancel()
                }
            }
        }
    })
