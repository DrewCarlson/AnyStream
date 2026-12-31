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
import anystream.db.TrackPreferencesDao
import anystream.json
import anystream.models.SubtitleMode
import anystream.models.TrackPreferences
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.put
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.bearer
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.mockk.mockk

class TrackPreferencesRoutesTest :
    FunSpec({
        test("users read and change their own preferences") {
            val stored = mutableMapOf<UserId, TrackPreferences>()
            val dao = mockk<TrackPreferencesDao> {
                coEvery { find(any()) } answers { stored[UserId(arg<Any>(0).toString())] ?: TrackPreferences() }
                coEvery { save(any(), any()) } answers { stored[UserId(arg<Any>(0).toString())] = arg(1) }
            }
            testApplication {
                application {
                    install(ContentNegotiation) { json(json) }
                    install(Authentication) {
                        bearer { authenticate { UserSession(UserId(it.token), emptySet()) } }
                    }
                    routing { TrackPreferencesRoutes(dao).init(this) }
                }

                suspend fun put(body: String) =
                    client.put("/track-preferences") {
                        bearerAuth("one")
                        contentType(ContentType.Application.Json)
                        setBody(body)
                    }

                suspend fun read(user: String): TrackPreferences =
                    json.decodeFromString(client.get("/track-preferences") { bearerAuth(user) }.bodyAsText())

                client.get("/track-preferences").status shouldBe HttpStatusCode.Unauthorized
                put("""{"audioLanguages":["en","German","ger"],"subtitleMode":"ALWAYS"}""").status shouldBe HttpStatusCode.OK
                read("one") shouldBe TrackPreferences(listOf("eng", "deu"), subtitleMode = SubtitleMode.ALWAYS)
                read("two") shouldBe TrackPreferences()

                put("""{"audioLanguages":["Klingonese"]}""").status shouldBe HttpStatusCode.UnprocessableEntity
                put("""{"subtitleLanguages":["original"]}""").status shouldBe HttpStatusCode.UnprocessableEntity
                put("nonsense").status shouldBe HttpStatusCode.UnprocessableEntity
                read("one").audioLanguages shouldBe listOf("eng", "deu")

                put("""{"audioLanguages":["original","de"]}""").status shouldBe HttpStatusCode.OK
                read("one").audioLanguages shouldBe listOf("original", "deu")
            }
        }
    })
