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

import anystream.models.UserPublic
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SettingView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class SettingsIntegrationTest :
    FunSpec({

        test("GET /api/settings returns seeded rows") {
            integrationTest {
                val session = signupAdmin()
                val response = client.get("/api/settings") { withSession(session) }
                response.status shouldBe HttpStatusCode.OK
                val rows = response.body<List<SettingView>>()
                rows.shouldNotBeEmpty()
                rows.map { it.key } shouldContain "libraries.scan_on_add"
            }
        }

        test("PUT /api/settings/{key} updates the value") {
            integrationTest {
                val session = signupAdmin()
                val response = client.put("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SettingUpdateRequest("false"))
                }
                response.status shouldBe HttpStatusCode.OK
                val updated = response.body<SettingView>()
                updated.value shouldBe "false"

                val refetched = client
                    .get("/api/settings/libraries.scan_on_add") {
                        withSession(session)
                    }.body<SettingView>()
                refetched.value shouldBe "false"
            }
        }

        test("PUT rejects an invalid bool") {
            integrationTest {
                val session = signupAdmin()
                val response = client.put("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SettingUpdateRequest("nope"))
                }
                response.status shouldBe HttpStatusCode.BadRequest
            }
        }

        test("PUT only accepts networks as the home network") {
            integrationTest {
                val session = signupAdmin()
                mapOf(
                    "" to HttpStatusCode.OK,
                    "203.0.113.7, 10.0.0.0/8,2001:db8::/56" to HttpStatusCode.OK,
                    "\"10.0.0.0/8\"" to HttpStatusCode.OK,
                    "10.0.0.0/8, home.example" to HttpStatusCode.BadRequest,
                    "10.0.0.0/33" to HttpStatusCode.BadRequest,
                    "10.0.0.0/8 192.168.0.0/16" to HttpStatusCode.BadRequest,
                ).forEach { (value, status) ->
                    val response = client.put("/api/settings/streaming.local_networks") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(SettingUpdateRequest(value))
                    }
                    response.status shouldBe status
                }
            }
        }

        test("TVs without an app only get something as a user who can watch") {
            integrationTest {
                val session = signupAdmin()
                client.get("/api/dlna/description.xml").status shouldBe HttpStatusCode.NotFound

                suspend fun update(
                    key: String,
                    value: String,
                ) = client
                    .put("/api/settings/$key") {
                        withSession(session)
                        contentType(ContentType.Application.Json)
                        setBody(SettingUpdateRequest(value))
                    }.status
                update("dlna.enabled", "true") shouldBe HttpStatusCode.BadRequest
                update("dlna.user", "nobody") shouldBe HttpStatusCode.BadRequest
                val username = client
                    .get("/api/users") { withSession(session) }
                    .body<List<UserPublic>>()
                    .single()
                    .username
                update("dlna.user", username) shouldBe HttpStatusCode.OK
            }
        }

        test("POST /reset restores the default value") {
            integrationTest {
                val session = signupAdmin()
                client.put("/api/settings/libraries.scan_on_add") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(SettingUpdateRequest("false"))
                }
                val resetResponse = client.post("/api/settings/libraries.scan_on_add/reset") {
                    withSession(session)
                }
                resetResponse.status shouldBe HttpStatusCode.OK
                val view = resetResponse.body<SettingView>()
                view.value shouldBe view.defaultValue
            }
        }
    })
