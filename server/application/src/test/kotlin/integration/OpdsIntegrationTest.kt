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
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.SwitchProfileResponse
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.basicAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class OpdsIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.createKey(session: String): String =
            client
                .post("/api/api-keys") {
                    withSession(session)
                    contentType(ContentType.Application.Json)
                    setBody(CreateApiKeyBody("Reader", isReadOnly = true))
                }.body<CreateApiKeyResponse>()
                .key

        test("a reading app searches with the key of a user or profile, which is no login for the API") {
            integrationTest {
                val admin = signupAdmin()
                val library = TestLibrary(db)
                library.addBook("Saga One")
                library.addBook("Another")
                val key = createKey(admin)

                suspend fun get(
                    path: String,
                    name: String = "admin",
                    password: String = key,
                ) = client.get(path) { basicAuth(name, password) }

                get("/opds").status shouldBe HttpStatusCode.OK
                get("/opds/search?q=sag").bodyAsText().run {
                    this shouldContain "<title>Saga One</title>"
                    this shouldNotContain "Another"
                }
                get("/opds", password = "supersecret").status shouldBe HttpStatusCode.Unauthorized
                get("/api/home").status shouldBe HttpStatusCode.Unauthorized

                val profile = createProfile(admin)
                val profileKey = createKey(switchProfile(admin, profile).body<SwitchProfileResponse>().token)
                get("/opds", "Profile", profileKey).status shouldBe HttpStatusCode.OK
                get("/opds", "admin", profileKey).status shouldBe HttpStatusCode.Unauthorized
            }
        }
    })
