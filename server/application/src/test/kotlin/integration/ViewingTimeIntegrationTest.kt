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

import anystream.models.UserId
import anystream.models.api.ExtraViewingTimeBody
import anystream.models.api.SwitchProfileResponse
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.http.ContentType
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType

class ViewingTimeIntegrationTest :
    FunSpec({
        suspend fun IntegrationTestScope.send(
            session: String,
            method: HttpMethod,
            userId: UserId,
            path: String = "",
            body: Any? = null,
        ): HttpResponse =
            client.request("/api/household/profiles/$userId/viewing-time$path") {
                this.method = method
                withSession(session)
                if (body != null) {
                    contentType(ContentType.Application.Json)
                    setBody(body)
                }
            }

        val nothing = ViewingLimits(List(7) { ViewingDay(maxMinutes = 0) }, "Europe/Berlin")

        test("the user who manages a profile limits it and adds time") {
            integrationTest {
                val viewer = signupInvited(signupAdmin(), "viewer")
                val profile = createProfile(viewer)
                send(viewer, HttpMethod.Get, profile).body<ViewingTime>().run { limits to minutesLeft } shouldBe (ViewingLimits() to null)

                send(viewer, HttpMethod.Put, profile, body = nothing).body<ViewingTime>().minutesLeft shouldBe 0
                send(viewer, HttpMethod.Get, profile).body<ViewingTime>().run {
                    limits shouldBe nothing
                    timeZone shouldBe "Europe/Berlin"
                }
                send(viewer, HttpMethod.Post, profile, "/extra", ExtraViewingTimeBody(15)).status shouldBe HttpStatusCode.OK

                listOf(
                    ViewingLimits(emptyList()),
                    nothing.copy(timeZone = "Nowhere/City"),
                    nothing.copy(days = List(7) { ViewingDay(fromMinute = 600, untilMinute = 600) }),
                ).forEach { send(viewer, HttpMethod.Put, profile, body = it).status shouldBe HttpStatusCode.UnprocessableEntity }
                send(viewer, HttpMethod.Post, profile, "/extra", ExtraViewingTimeBody(600)).status shouldBe
                    HttpStatusCode.UnprocessableEntity
            }
        }

        test("nobody else can change it, and users who sign in have none") {
            integrationTest {
                val admin = signupAdmin()
                val viewer = signupInvited(admin, "viewer")
                val viewerId = currentUserId(viewer)
                val profile = createProfile(viewer)
                send(viewer, HttpMethod.Get, viewerId).status shouldBe HttpStatusCode.NotFound
                send(admin, HttpMethod.Put, profile, body = nothing).status shouldBe HttpStatusCode.NotFound

                val token = switchProfile(viewer, profile).body<SwitchProfileResponse>().token
                send(token, HttpMethod.Get, profile).status shouldBe HttpStatusCode.NotFound
                send(token, HttpMethod.Put, profile, body = ViewingLimits()).status shouldBe HttpStatusCode.NotFound
                send(token, HttpMethod.Post, profile, "/extra", ExtraViewingTimeBody(15)).status shouldBe HttpStatusCode.NotFound
            }
        }
    })
