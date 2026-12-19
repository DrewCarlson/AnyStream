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

import anystream.db.TestLibrary
import anystream.models.ContentAccess
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class SubsonicIntegrationTest :
    FunSpec({
        test("a music app signs in with an API key and only sees what its user can see") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addAlbum("album", minAge = 6)
                library.addAlbum("adult", minAge = 18)
                val viewer = signupInvited(admin, "viewer", ContentAccess(maxAge = 12))
                val key = client
                    .post("/api/api-keys") {
                        withSession(viewer)
                        contentType(ContentType.Application.Json)
                        setBody(CreateApiKeyBody("Music app"))
                    }.body<CreateApiKeyResponse>()
                    .key

                suspend fun search(password: String) =
                    client.get("/rest/search3.view") {
                        parameter("u", "viewer")
                        parameter("p", password)
                        parameter("query", "")
                    }
                val found = search(key)
                found.status shouldBe HttpStatusCode.OK
                found.contentType()?.withoutParameters() shouldBe ContentType.Application.Xml
                found.bodyAsText().let {
                    it shouldContain "status=\"ok\""
                    it shouldContain "id=\"album-1\""
                    it shouldNotContain "adult"
                }
                search("supersecret").bodyAsText() shouldContain "code=\"40\""
                client.get("/api/rest/ping").status shouldBe HttpStatusCode.NotFound
            }
        }
    })
