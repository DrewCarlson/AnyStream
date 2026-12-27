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
package anystream.integration

import anystream.models.ContentAccess
import anystream.models.api.CLIENT_HEADER
import anystream.models.api.CreateSessionBody
import anystream.models.api.CreateWebhookResponse
import anystream.models.api.DEVICE_HEADER
import anystream.models.api.WebhookBody
import anystream.models.api.WebhookEvent
import anystream.models.api.WebhookInfo
import anystream.models.api.WebhookResult
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.OutgoingContent
import io.ktor.http.contentType
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.seconds

private const val WEBHOOKS = "/api/admin/webhooks"
private const val ADDRESS = "http://192.168.1.10:8123/api/webhook/anystream"

class WebhooksIntegrationTest :
    FunSpec({
        val received = CopyOnWriteArrayList<String>()
        val receive: ExternalHttpHandler = { request ->
            if (request.url.toString() == ADDRESS) {
                received += (request.body as OutgoingContent.ByteArrayContent).bytes().decodeToString()
                respond("")
            } else {
                null
            }
        }

        beforeTest { received.clear() }

        test("administrators add, test, change and delete webhooks") {
            integrationTest(httpHandler = receive) {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)
                val body = WebhookBody(" Home ", " $ADDRESS ", setOf(WebhookEvent.TITLES_ADDED))
                client.get(WEBHOOKS) { withSession(viewer) }.status shouldBe HttpStatusCode.Forbidden
                postWebhook(viewer, body).status shouldBe HttpStatusCode.Forbidden

                val created = postWebhook(admin, body).body<CreateWebhookResponse>()
                val id = created.webhook.id
                getWebhooks(admin) shouldBe listOf(created.webhook)
                created.webhook.name shouldBe "Home"
                created.webhook.url shouldBe ADDRESS
                client.get(WEBHOOKS) { withSession(admin) }.bodyAsText() shouldNotContain created.secret

                val result = client.post("$WEBHOOKS/$id/test") { withSession(admin) }.body<WebhookResult>()
                result.problem.shouldBeNull()
                received.single().contains("\"event\":\"test\"") shouldBe true
                getWebhooks(admin).single().lastResult shouldBe result

                client
                    .put("$WEBHOOKS/$id") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(WebhookBody("Lights", ADDRESS, setOf(WebhookEvent.PLAYBACK_STARTED), isEnabled = false))
                    }.status shouldBe HttpStatusCode.OK
                val changed = getWebhooks(admin).single()
                changed.name shouldBe "Lights"
                changed.events shouldBe setOf(WebhookEvent.PLAYBACK_STARTED)
                changed.isEnabled shouldBe false

                client
                    .put("$WEBHOOKS/$id") {
                        withSession(admin)
                        contentType(ContentType.Application.Json)
                        setBody(WebhookBody("Lamps", ADDRESS, events = null))
                    }.status shouldBe HttpStatusCode.OK
                getWebhooks(admin).single().run {
                    name shouldBe "Lamps"
                    events shouldBe setOf(WebhookEvent.PLAYBACK_STARTED)
                    isEnabled shouldBe true
                }

                client.delete("$WEBHOOKS/$id") { withSession(admin) }.status shouldBe HttpStatusCode.OK
                client.delete("$WEBHOOKS/$id") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                client.post("$WEBHOOKS/$id/test") { withSession(admin) }.status shouldBe HttpStatusCode.NotFound
                getWebhooks(admin).shouldBeEmpty()
            }
        }

        test("only complete webhooks with a web address are stored") {
            integrationTest {
                val admin = signupAdmin()
                val events = setOf(WebhookEvent.JOB_FAILED)
                val addresses = listOf("", "home.test", "//home.test", "ftp://home.test/", "file:///etc/passwd", "http://", "http:///path")
                val invalid = addresses.map { WebhookBody("Home", it, events) } +
                    WebhookBody("", ADDRESS, events) +
                    WebhookBody("Home", ADDRESS, emptySet()) +
                    WebhookBody("Home", ADDRESS, events = null)
                invalid.forEach { webhook ->
                    withClue(webhook) { postWebhook(admin, webhook).status shouldBe HttpStatusCode.UnprocessableEntity }
                }
                getWebhooks(admin).shouldBeEmpty()
            }
        }

        test("a new device is told") {
            integrationTest(httpHandler = receive) {
                val admin = signupAdmin()
                postWebhook(admin, WebhookBody("Home", ADDRESS, setOf(WebhookEvent.USER_NEW_DEVICE)))
                var devices = 0
                // The server may not listen yet when the first one signs in.
                eventually(10.seconds) {
                    devices += 1
                    client.post("/api/users/session") {
                        header(DEVICE_HEADER, "Phone$devices")
                        header(CLIENT_HEADER, "Android")
                        contentType(ContentType.Application.Json)
                        setBody(CreateSessionBody("admin", "supersecret"))
                    }
                    received.any { "user.new_device" in it && "Phone" in it } shouldBe true
                }
            }
        }
    })

private suspend fun IntegrationTestScope.postWebhook(
    session: String,
    webhook: WebhookBody,
) = client.post(WEBHOOKS) {
    withSession(session)
    contentType(ContentType.Application.Json)
    setBody(webhook)
}

private suspend fun IntegrationTestScope.getWebhooks(session: String): List<WebhookInfo> =
    client.get(WEBHOOKS) { withSession(session) }.body()
