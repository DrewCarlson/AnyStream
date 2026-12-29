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

import anystream.client.AnyStreamClientException
import anystream.client.json
import anystream.models.AvatarColor
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.FindingUsers
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestError
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.Notification
import anystream.models.api.Profile
import anystream.models.api.SwitchProfileResponse
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.content.TextContent
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class HouseholdApiTest :
    FunSpec({
        val owner = UserPublic(UserId("owner"), "owner", "Owner")
        val child = UserPublic(UserId("child"), "child", "Child", AvatarColor.TEAL, isManaged = true)
        val viewer = setOf(Permission.ViewCollection)
        val switched = json.encodeToString(SwitchProfileResponse("child-token", child, viewer))

        fun request(id: Int) = JoinRequest(id, child, Instant.fromEpochSeconds(id.toLong()))

        fun requestsJson(received: List<JoinRequest>) =
            json.encodeToString(JoinRequestsResponse(received, emptyList(), emptyList(), FindingUsers.FULL_USERNAME))

        suspend fun withCore(
            handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData,
            block: suspend (AnyStreamApiCore) -> Unit,
        ) {
            val (core, engine) = fakeCore { handler(it) }
            core.sessionManager.replace("owner-token", owner, setOf(Permission.Global))
            try {
                block(core)
            } finally {
                core.scope.cancel()
                engine.close()
            }
        }

        test("the next session is used after a switch") {
            withCore({ request ->
                (request.body as TextContent).text shouldBe """{"userId":"child","pin":"1234"}"""
                // The server sends the session of the request with every answer.
                respond(
                    switched,
                    headers = headersOf(
                        "Content-Type" to listOf("application/json"),
                        "as-user-session" to listOf("owner-token"),
                    ),
                )
            }) { core ->
                HouseholdApiClient(core).switchProfile(child.id, "1234") shouldBe SwitchProfileResult.Switched
                core.sessionManager.run { Triple(fetchToken(), fetchUser(), fetchPermissions()) } shouldBe
                    Triple("child-token", child, viewer)
            }
        }

        test("a refused switch keeps the session") {
            listOf(
                HttpStatusCode.Forbidden to SwitchProfileResult.WrongPin,
                HttpStatusCode.Conflict to SwitchProfileResult.PinRequired,
                HttpStatusCode.PreconditionFailed to SwitchProfileResult.OwnPinRequired,
                HttpStatusCode.NotFound to SwitchProfileResult.NotFound,
                HttpStatusCode.TooManyRequests to SwitchProfileResult.TooManyAttempts(30.seconds),
            ).forEach { (status, result) ->
                withCore({ respond("", status, headersOf("Retry-After", "30")) }) { core ->
                    HouseholdApiClient(core).switchProfile(child.id, null) shouldBe result
                    core.sessionManager.fetchToken() shouldBe "owner-token"
                }
            }
            withCore({ respond("", HttpStatusCode.InternalServerError) }) { core ->
                shouldThrow<AnyStreamClientException> { HouseholdApiClient(core).switchProfile(child.id, null) }
                core.sessionManager.fetchToken() shouldBe "owner-token"
            }
        }

        test("a switch is finished when it is cancelled, unless the user logged out") {
            listOf(false to "child-token", true to null).forEach { (isLoggedOut, token) ->
                val isAsked = CompletableDeferred<Unit>()
                val answer = CompletableDeferred<Unit>()
                withCore({
                    isAsked.complete(Unit)
                    answer.await()
                    respondJson(switched)
                }) { core ->
                    coroutineScope {
                        val switch = launch { HouseholdApiClient(core).switchProfile(child.id, null) }
                        isAsked.await()
                        if (isLoggedOut) core.sessionManager.clear()
                        switch.cancel()
                        answer.complete(Unit)
                        switch.cancelAndJoin()
                    }
                    core.sessionManager.fetchToken() shouldBe token
                }
            }
        }

        test("the old token can end before the answer to a switch arrives") {
            listOf(
                HttpStatusCode.OK to "child-token",
                HttpStatusCode.NotFound to null,
                HttpStatusCode.Unauthorized to null,
                HttpStatusCode.InternalServerError to null,
            ).forEach { (status, token) ->
                val isAsked = CompletableDeferred<Unit>()
                val hasEnded = CompletableDeferred<Unit>()
                withCore({ request ->
                    if (request.url.encodedPath == "/api/household/switch") {
                        isAsked.complete(Unit)
                        hasEnded.await()
                        respondJson(switched, status)
                    } else {
                        respond("", HttpStatusCode.Unauthorized)
                    }
                }) { core ->
                    val tokenBefore = coroutineScope {
                        val switch = async { runCatching { HouseholdApiClient(core).switchProfile(child.id, null) } }
                        isAsked.await()
                        shouldThrow<AnyStreamClientException> { UserApiClient(core).getDevices() }
                        core.sessionManager.fetchToken().also {
                            hasEnded.complete(Unit)
                            switch.await()
                        }
                    }
                    tokenBefore shouldBe "owner-token"
                    core.sessionManager.fetchToken() shouldBe token
                    core.sessionManager.fetchUser() shouldBe child.takeIf { token != null }
                }
            }
        }

        test("late answers for the user before change nothing") {
            val isAsked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            withCore({
                isAsked.complete(Unit)
                answer.await()
                respond("[]", headers = headersOf("Content-Type" to listOf("application/json"), "as-user-session" to listOf("other-token")))
            }) { core ->
                coroutineScope {
                    val request = async { UserApiClient(core).getDevices() }
                    isAsked.await()
                    core.sessionManager.replace("child-token", child, viewer)
                    answer.complete(Unit)
                    request.await()
                }
                core.sessionManager.fetchToken() shouldBe "child-token"
            }
        }

        test("libraries are only those of the user, also when an answer is late or the app was closed") {
            val library = Library(LibraryId("library"), MediaKind.MOVIE, "Movies")
            val isAsked = CompletableDeferred<Unit>()
            val answer = CompletableDeferred<Unit>()
            val store = InMemoryDataStore().apply {
                write("libraries", json.encodeToString(listOf(library)))
                write("libraries_user", owner.id.value)
            }
            withCore({ request ->
                if (request.headers["as-user-session"] == "child-token") {
                    respondJson("", HttpStatusCode.InternalServerError)
                } else {
                    isAsked.complete(Unit)
                    answer.await()
                    respondJson(json.encodeToString(listOf(library)))
                }
            }) { core ->
                val libraries = LibraryApiClient(core, store)
                coroutineScope {
                    val late = async { libraries.getLibraries() }
                    isAsked.await()
                    eventually(5.seconds) { libraries.libraries.value shouldBe listOf(library) }

                    core.sessionManager.replace("child-token", child, viewer)

                    eventually(5.seconds) { libraries.libraries.value.shouldBeEmpty() }
                    answer.complete(Unit)
                    late.await()
                }
                libraries.libraries.value.shouldBeEmpty()
                store.read("libraries") shouldBe null
            }
            // It was closed before the change was noticed.
            store.write("libraries", json.encodeToString(listOf(library)))
            store.write("libraries_user", owner.id.value)
            withCore({ respondJson("", HttpStatusCode.InternalServerError) }) { core ->
                core.sessionManager.replace("child-token", child, viewer)
                val libraries = LibraryApiClient(core, store)
                eventually(5.seconds) { store.read("libraries") shouldBe null }
                libraries.libraries.value.shouldBeEmpty()
            }
        }

        test("the list of profiles updates the name of the user") {
            val renamed = UserPublic(owner.id, "owner", "Renamed", AvatarColor.RED)
            withCore(
                { respondJson(json.encodeToString(listOf(Profile(renamed, hasPin = false), Profile(child, hasPin = false)))) },
            ) { core ->
                HouseholdApiClient(core).getProfiles()?.map { it.user } shouldBe listOf(renamed, child)
                core.sessionManager.fetchUser() shouldBe renamed
                core.sessionManager.fetchToken() shouldBe "owner-token"
            }
        }

        test("an older server has no profiles, also when it answers with the web client") {
            withCore({ respond("", HttpStatusCode.NotFound) }) { core -> HouseholdApiClient(core).getProfiles() shouldBe null }
            withCore({ respond("<html></html>", headers = headersOf("Content-Type", "text/html; charset=UTF-8")) }) { core ->
                HouseholdApiClient(core).getProfiles() shouldBe null
            }
            withCore({ respond("", HttpStatusCode.BadGateway) }) { core ->
                shouldThrow<AnyStreamClientException> { HouseholdApiClient(core).getProfiles() }
            }
        }

        test("requests to join are kept for whoever is signed in, and loaded again after a change") {
            val events = MutableSharedFlow<Notification>()
            val ids = MutableStateFlow(listOf(1))
            withCore({ respondJson(requestsJson(ids.value.map { request(it) })) }) { core ->
                val client = HouseholdApiClient(core, events)
                coroutineScope {
                    val keeping = launch { client.keepRequests() }
                    eventually(5.seconds) {
                        client.requests.value
                            ?.received
                            ?.map { it.id } shouldBe listOf(1)
                    }
                    ids.value = listOf(2, 1)
                    events.subscriptionCount.first { it > 0 }
                    events.emit(Notification.HouseholdRequestsChanged(owner.id))
                    eventually(5.seconds) {
                        client.requests.value
                            ?.received
                            ?.map { it.id } shouldBe listOf(2, 1)
                    }
                    core.sessionManager.replace("child-token", child, viewer)
                    eventually(5.seconds) { client.requests.value?.userId shouldBe child.id }
                    keeping.cancelAndJoin()
                }
            }
        }

        test("older servers have no requests to join, and others don't tell those who can't use them") {
            withCore({ respond("", HttpStatusCode.NotFound) }) { core ->
                HouseholdApiClient(core).run {
                    getRequests() shouldBe null
                    getBlocked().shouldBeEmpty()
                }
            }
            withCore({ respond("<html></html>", headers = headersOf("Content-Type", "text/html; charset=UTF-8")) }) { core ->
                HouseholdApiClient(core).getRequests() shouldBe null
            }
            withCore({ respond("", HttpStatusCode.Forbidden) }) { core -> HouseholdApiClient(core).getRequests() shouldBe null }
            withCore({ respond("", HttpStatusCode.BadGateway) }) { core ->
                shouldThrow<AnyStreamClientException> { HouseholdApiClient(core).getRequests() }
            }
        }

        test("a problem that only newer servers know is still a refusal") {
            withCore({ respondJson("""{"problem":"FULL_MOON","until":null}""", HttpStatusCode.Conflict) }) { core ->
                HouseholdApiClient(core).join(1) shouldBe JoinRequestError(null)
            }
            json.decodeFromString<JoinRequestsResponse>("""{"received":[],"sent":[],"joined":[],"finding":"BY_MAIL"}""").finding shouldBe
                null
        }

        test("a search after too many tells how long to wait") {
            withCore({ respond("", HttpStatusCode.TooManyRequests, headersOf("Retry-After", "4")) }) { core ->
                HouseholdApiClient(core).findUsers("anna") shouldBe FindUsersResult.TooManyAttempts(4.seconds)
            }
        }

        test("colors of a newer server are ignored") {
            json
                .decodeFromString<UserPublic>("""{"id":"a","username":"a","displayName":"A","avatarColor":"PLAID"}""") shouldBe
                UserPublic(UserId("a"), "a", "A")
        }
    })
