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
package anystream.presentation.household

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.FindingUsers
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestsResponse
import anystream.presentation.FakeServer
import anystream.presentation.app.AppMessage
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.requests.RequestCounts
import anystream.presentation.requests.requestCounts
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.answer
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val REQUESTS = "/api/household/requests"
private val START = Instant.parse("2026-12-29T10:00:00Z")

class HouseholdMessagesTest :
    FunSpec({
        val anna = UserPublic(UserId("anna"), "anna", "Anna")
        val profiles = Routes.SettingsPage("profiles")

        fun person(name: String) = UserPublic(UserId(name.lowercase()), name.lowercase(), name)

        fun request(
            id: Int,
            name: String = "Drew",
        ) = JoinRequest(id, person(name), createdAt = START + id.minutes)

        fun joined(
            id: Int,
            name: String,
        ) = JoinRequest(id, person(name), createdAt = START, decidedAt = START + id.minutes)

        fun response(
            received: List<JoinRequest> = emptyList(),
            joined: List<JoinRequest> = emptyList(),
        ) = JoinRequestsResponse(received, emptyList(), joined, FindingUsers.FULL_USERNAME)

        data class Shown(
            val counts: RequestCounts,
            val message: AppMessage?,
        )

        @Composable
        fun shown(
            client: AnyStreamClient,
            route: Routes? = Routes.Home,
            onOpen: (Routes) -> Unit = {},
        ): Shown {
            LaunchedEffect(Unit) { client.household.keepRequests() }
            return Shown(requestCounts(client, anna.id), householdMessage(client, anna.id, route, onOpen))
        }

        fun FakeServer.clientOfAnna() = client().also { session.writeUser(anna) }

        test("texts tell who asks and who has joined") {
            val first = response(listOf(request(1)), listOf(joined(2, "Kim")))
            first.toNotice(since = null).shouldNotBeNull().run {
                title shouldBe "Drew asks you to join their household"
                opens shouldBe Routes.SettingsThing("profiles", ThingKind.PROFILE, "request-1")
                until shouldBe START + 2.minutes
                text.shouldBeNull()
            }
            first.toNotice(START).shouldNotBeNull().run {
                title shouldBe "Drew asks you to join their household"
                text shouldBe "Kim joined your household"
            }
            val many = response(listOf(request(3), request(4, "Kim"))).toNotice(START)
            many?.title shouldBe "2 requests to join a household"
            many?.opens shouldBe profiles
            response(joined = listOf(joined(1, "Kim"))).toNotice(START).shouldNotBeNull().run {
                title shouldBe "Kim joined your household"
                text.shouldBeNull()
            }
            response(joined = listOf(joined(1, "Kim"), joined(2, "Ben"))).toNotice(START)?.title shouldBe "2 people joined your household"
            // What happened before isn't new for a new device, and nothing is told twice.
            response(joined = listOf(joined(1, "Kim"))).toNotice(since = null).shouldBeNull()
            first.toNotice(START + 2.minutes).shouldBeNull()
        }

        test("a request is told once, but not while something plays or on the page with the answers") {
            val server = FakeServer()
            server.answer(REQUESTS, response(listOf(request(1))))
            val client = server.clientOfAnna()
            var route by mutableStateOf<Routes?>(Routes.Home)
            val opened = mutableListOf<Routes>()
            present({ shown(client, route, opened::add) }) { models ->
                models.awaitModel<Shown> { it.message != null }.counts.household shouldBe 1
                route = Routes.Player(MediaLinkId("file"))
                models.awaitModel<Shown> { it.message == null }
                route = Routes.Home
                val message = models.awaitModel<Shown> { it.message != null }.message.shouldNotBeNull()
                message.wasTold() shouldBe false
                message.onOpen()
                message.wasTold() shouldBe true
                models.awaitModel<Shown> { it.message == null }
                opened shouldBe listOf(Routes.SettingsThing("profiles", ThingKind.PROFILE, "request-1"))

                // The list shows it itself, so it isn't told after it was left.
                route = profiles
                server.answer(REQUESTS, response(listOf(request(2, "Kim"), request(1))))
                server.bodies["$REQUESTS/99"] = { "" }
                client.household.withdraw(99)
                models.awaitModel<Shown> { it.counts.household == 2 }
                delay(1.seconds)
                route = Routes.Home
                delay(1.seconds)
                models.awaitModel<Shown>().message.shouldBeNull()
            }
        }

        test("what the system has told isn't told again by the app, and goes away once it was answered") {
            val server = FakeServer()
            server.answer(REQUESTS, response(joined = listOf(joined(1, "Kim"))))
            val client = server.clientOfAnna()
            var answered = 0
            findHouseholdNotice(client, anna.id) { answered += 1 }.shouldBeNull()
            answered shouldBe 1
            server.answer(REQUESTS, response(listOf(request(2)), listOf(joined(1, "Kim"))))
            val notice = findHouseholdNotice(client, anna.id) { answered += 1 }.shouldNotBeNull()
            answered shouldBe 1
            client.shownHouseholdNews.write(anna.id, notice.until)
            findHouseholdNotice(client, anna.id).shouldBeNull()
            present({ shown(client) }) { models ->
                models.awaitModel<Shown> { it.counts.household == 1 }
                delay(1.seconds)
                models.awaitModel<Shown>().message.shouldBeNull()
            }
            server.session.writeUser(person("Ben"))
            server.answer(REQUESTS, response(listOf(request(3))))
            findHouseholdNotice(client, anna.id).shouldBeNull()
        }

        test("nothing is told with an older server") {
            val server = FakeServer().apply { missing += REQUESTS }
            findHouseholdNotice(server.clientOfAnna(), anna.id).shouldBeNull()
        }
    })
