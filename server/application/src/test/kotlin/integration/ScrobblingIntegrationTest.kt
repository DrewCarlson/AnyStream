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
import anystream.models.api.ScrobbleConnection
import anystream.models.api.ScrobbleService.LISTENBRAINZ
import anystream.models.api.ScrobbleTokenBody
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

private const val PATH = "/api/scrobbling"

class ScrobblingIntegrationTest :
    FunSpec({
        test("users connect their own accounts, and nobody gets the token back") {
            integrationTest(
                httpHandler = { request ->
                    if (request.url.host == "api.listenbrainz.org") respond("""{"valid":true,"user_name":"lea"}""") else null
                },
            ) {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer", ContentAccess.All)

                suspend fun find(session: String) = client.get(PATH) { withSession(session) }
                client.get(PATH).status shouldBe HttpStatusCode.Unauthorized
                find(viewer).body<List<ScrobbleConnection>>() shouldBe listOf(ScrobbleConnection(LISTENBRAINZ))
                client
                    .put("$PATH/$LISTENBRAINZ") {
                        withSession(viewer)
                        contentType(ContentType.Application.Json)
                        setBody(ScrobbleTokenBody("private-token"))
                    }.status shouldBe HttpStatusCode.OK
                find(viewer).run {
                    bodyAsText() shouldNotContain "private-token"
                    body<List<ScrobbleConnection>>() shouldBe listOf(ScrobbleConnection(LISTENBRAINZ, "lea"))
                }
                find(admin).body<List<ScrobbleConnection>>() shouldBe listOf(ScrobbleConnection(LISTENBRAINZ))
                db.fetch("SELECT * FROM scrobble_account").toString() shouldNotContain "private-token"

                listOf("TRAKT", "unknown").forEach { service ->
                    client.post("$PATH/$service/login") { withSession(viewer) }.status shouldBe HttpStatusCode.NotFound
                }
                client.delete("$PATH/$LISTENBRAINZ") { withSession(viewer) }.status shouldBe HttpStatusCode.OK
                find(viewer).body<List<ScrobbleConnection>>() shouldBe listOf(ScrobbleConnection(LISTENBRAINZ))
            }
        }
    })
