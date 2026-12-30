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

import anystream.integration.IntegrationTestScope.Companion.SESSION_HEADER
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.API_KEY_HEADER
import anystream.models.api.AddAccountBody
import anystream.models.api.AskToJoinBody
import anystream.models.api.CreateApiKeyBody
import anystream.models.api.CreateApiKeyResponse
import anystream.models.api.DeclineToJoinBody
import anystream.models.api.FindUsersBody
import anystream.models.api.FindingUsers
import anystream.models.api.JoinHouseholdBody
import anystream.models.api.JoinProblem
import anystream.models.api.JoinRequestError
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.SettingUpdateRequest
import anystream.models.api.SwitchProfileResponse
import anystream.models.api.UserPrivacy
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.ktor.client.call.body
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days

private const val OWNER_PIN = "1234"
private const val PASSWORD = "supersecret"
private const val REQUESTS = "/requests"

class HouseholdRequestsIntegrationTest :
    FunSpec({
        test("somebody is found, asked and joins with a PIN of their own") {
            integrationTest {
                val people = signupPeople("drew", "anna", permission = Permission.Global)
                val (drew, anna) = people
                find(drew.session, "ANNA").single().run { listOf(id, displayName, isManaged) } shouldBe listOf(anna.id, "anna", false)
                // Nothing else is told about them.
                val found = call(drew.session, HttpMethod.Post, "$REQUESTS/search", FindUsersBody("anna")).bodyAsText()
                listOf("ermission", "ogin", "ousehold").forEach { found shouldNotContain it }
                ask(drew, anna, ownerPin = null) shouldBe JoinProblem.OWNER_PIN_REQUIRED
                getRequests(anna).received.shouldBeEmpty()

                ask(drew, anna) shouldBe null

                getRequests(drew)
                    .sent
                    .single()
                    .user.id shouldBe anna.id
                val request = getRequests(anna).received.single()
                request.user.id shouldBe drew.id
                request.problem.shouldBeNull()
                accept(anna, request.id, pin = null) shouldBe JoinProblem.PIN_REQUIRED
                accept(anna, request.id, pin = "5678") shouldBe null

                getRequests(anna).run { received + sent + joined }.shouldBeEmpty()
                getRequests(anna).finding.shouldBeNull()
                getRequests(drew).run {
                    sent.shouldBeEmpty()
                    joined.single().user.id shouldBe anna.id
                }
                val profiles = call(drew.session, HttpMethod.Get, "/profiles").body<List<Profile>>()
                profiles.map { it.user.id to it.addedTo } shouldContainExactlyInAnyOrder listOf(drew.id to null, anna.id to "drew")
                val device = checkNotNull(login("drew", PASSWORD).headers[SESSION_HEADER])
                switchProfile(device, anna.id).status shouldBe HttpStatusCode.Forbidden
                val token = switchProfile(device, anna.id, "5678").body<SwitchProfileResponse>().token

                // Leaving signs out the devices of the household, and nobody is told that they joined anymore.
                call(anna.session, HttpMethod.Delete, "/accounts/${anna.id}").status shouldBe HttpStatusCode.OK
                call(token, HttpMethod.Get, "/profiles").status shouldBe HttpStatusCode.Unauthorized
                getRequests(drew).joined.shouldBeEmpty()
                call(anna.session, HttpMethod.Get, "/profiles")
                    .body<List<Profile>>()
                    .single()
                    .user.id shouldBe anna.id
            }
        }

        test("only the one who was asked can answer, once") {
            integrationTest {
                val (drew, anna, kim) = signupPeople("drew", "anna", "kimi")
                ask(drew, anna) shouldBe null
                val id = getRequests(anna).received.single().id
                listOf(drew, kim).forEach { other ->
                    accept(other, id) shouldBe JoinProblem.NOT_FOUND
                    decline(other, id) shouldBe HttpStatusCode.NotFound
                }
                listOf(anna, kim).forEach { withdraw(it, id) shouldBe HttpStatusCode.NotFound }
                accept(anna, id + 1) shouldBe JoinProblem.NOT_FOUND

                val answers = coroutineScope { List(5) { async { accept(anna, id) } }.awaitAll() }

                answers.count { it == null } shouldBe 1
                answers.filterNotNull().distinct() shouldBe listOf(JoinProblem.NOT_FOUND)
                decline(anna, id) shouldBe HttpStatusCode.NotFound
                withdraw(drew, id) shouldBe HttpStatusCode.NotFound
                getRequests(drew)
                    .joined
                    .single()
                    .user.id shouldBe anna.id
            }
        }

        test("two requests at the same time are one, and joining one household ends the others") {
            integrationTest {
                val (drew, anna, kim, sam) = signupPeople("drew", "anna", "kimi", "samy")
                val answers = coroutineScope { List(4) { async { ask(drew, anna) } }.awaitAll() }
                answers.count { it == null } shouldBe 1
                answers.filterNotNull().distinct() shouldBe listOf(JoinProblem.ALREADY_ASKED)
                ask(kim, anna) shouldBe null
                ask(anna, sam) shouldBe null
                val requests = getRequests(anna).received
                requests.map { it.user.id } shouldBe listOf(kim.id, drew.id)

                val joined = coroutineScope { requests.map { async { accept(anna, it.id) } }.awaitAll() }

                joined.count { it == null } shouldBe 1
                getRequests(anna).run { received + sent }.shouldBeEmpty()
                getRequests(sam).received.shouldBeEmpty()
                listOf(drew, kim).flatMap { getRequests(it).sent }.shouldBeEmpty()
                db.fetchValue("SELECT count(*) FROM user WHERE joined_household_id IS NOT NULL") shouldBe 1
            }
        }

        test("nobody learns why somebody can't be found or asked") {
            integrationTest {
                val people = signupPeople("drew", "hidden", "blocking", "disabled", "member", "worker")
                val drew = people[0]
                val (hidden, blocking, disabled, member) = people.drop(1)
                val child = createProfile(drew.session)
                db.execute("UPDATE user SET username = 'child' WHERE id = ?", child.value)
                val worker = people[5]
                db.execute("DELETE FROM user_permission WHERE user_id = ?", worker.id.value)
                call(hidden.session, HttpMethod.Put, "/privacy", UserPrivacy(false)).status shouldBe HttpStatusCode.OK
                call(hidden.session, HttpMethod.Get, "/privacy").body<UserPrivacy>().canBeFound shouldBe false
                ask(drew, blocking) shouldBe null
                decline(blocking, getRequests(blocking).received.single().id, block = true) shouldBe HttpStatusCode.OK
                withdraw(drew, getRequests(drew).sent.single().id) shouldBe HttpStatusCode.OK
                db.execute("UPDATE user SET disabled = 1 WHERE id = ?", disabled.id.value)
                call(drew.session, HttpMethod.Post, "/accounts", AddAccountBody("member", PASSWORD, pin = "5678")).status shouldBe
                    HttpStatusCode.OK

                val nobody = call(drew.session, HttpMethod.Post, "$REQUESTS/search", FindUsersBody("nobody"))
                val notAsked = call(drew.session, HttpMethod.Post, REQUESTS, AskToJoinBody(UserId("nobody"), OWNER_PIN))
                val hiddenPeople = listOf(
                    "hidden" to hidden.id,
                    "blocking" to blocking.id,
                    "disabled" to disabled.id,
                    "member" to member.id,
                    "worker" to worker.id,
                    "child" to child,
                    "drew" to drew.id,
                )
                hiddenPeople.forEach { (name, id) ->
                    withClue(name) {
                        val search = call(drew.session, HttpMethod.Post, "$REQUESTS/search", FindUsersBody(name))
                        listOf(search.status, search.bodyAsText()) shouldBe listOf(HttpStatusCode.OK, nobody.bodyAsText())
                        val answer = call(drew.session, HttpMethod.Post, REQUESTS, AskToJoinBody(id, OWNER_PIN))
                        listOf(answer.status, answer.bodyAsText()) shouldBe listOf(notAsked.status, notAsked.bodyAsText())
                    }
                }
                notAsked.status shouldBe HttpStatusCode.NotFound
            }
        }

        test("a blocked user still sees their request as waiting") {
            integrationTest {
                val (drew, anna) = signupPeople("drew", "anna")
                ask(drew, anna) shouldBe null
                val before = getRequests(drew)
                decline(anna, getRequests(anna).received.single().id, block = true) shouldBe HttpStatusCode.OK

                getRequests(drew) shouldBe before
                find(drew.session, "anna").single().id shouldBe anna.id
                ask(drew, anna) shouldBe JoinProblem.ALREADY_ASKED
                getRequests(anna).received.shouldBeEmpty()
                call(anna.session, HttpMethod.Get, "/blocked").body<List<UserPublic>>().single().id shouldBe drew.id
                // As if it was never answered.
                db.execute("UPDATE household_request SET created_at = ?", (Clock.System.now() - 15.days).toString())
                getRequests(drew).sent.shouldBeEmpty()
                find(drew.session, "anna").shouldBeEmpty()

                call(anna.session, HttpMethod.Delete, "/blocked/${drew.id}").status shouldBe HttpStatusCode.OK
                call(anna.session, HttpMethod.Delete, "/blocked/${drew.id}").status shouldBe HttpStatusCode.NotFound
                call(anna.session, HttpMethod.Get, "/blocked").body<List<UserPublic>>().shouldBeEmpty()
                find(drew.session, "anna").single().id shouldBe anna.id
            }
        }

        test("a request runs out, and after a no the same user has to wait") {
            integrationTest {
                val (drew, anna, kim) = signupPeople("drew", "anna", "kimi")
                ask(drew, anna) shouldBe null
                db.execute("UPDATE household_request SET created_at = ?", (Clock.System.now() - 15.days).toString())
                val old = db.fetchValue("SELECT id FROM household_request") as Int
                getRequests(anna).received.shouldBeEmpty()
                accept(anna, old) shouldBe JoinProblem.NOT_FOUND
                ask(drew, anna) shouldBe null

                decline(anna, getRequests(anna).received.single().id) shouldBe HttpStatusCode.OK

                val declined = getRequests(drew).sent.single()
                declined.canAskAgainAt shouldBe declined.decidedAt?.plus(7.days)
                val refused = call(drew.session, HttpMethod.Post, REQUESTS, AskToJoinBody(anna.id))
                refused.status shouldBe HttpStatusCode.Conflict
                refused.body<JoinRequestError>().run { problem to until } shouldBe (JoinProblem.DECLINED to declined.canAskAgainAt)
                ask(kim, anna) shouldBe null
                db.execute("UPDATE household_request SET decided_at = ? WHERE state = 'DECLINED'", (Clock.System.now() - 8.days).toString())
                getRequests(drew).sent.shouldBeEmpty()
                ask(drew, anna) shouldBe null
            }
        }

        test("one user can only ask a few others, and has to wait after many searches") {
            integrationTest {
                val people = signupPeople("drew", *Array(11) { "person$it" })
                val drew = people.first()
                val others = people.drop(1)
                others.take(5).forEach { ask(drew, it) shouldBe null }
                ask(drew, others[5]) shouldBe JoinProblem.TOO_MANY_REQUESTS
                getRequests(drew).sent.forEach { withdraw(drew, it.id) shouldBe HttpStatusCode.OK }
                getRequests(others[0]).received.shouldBeEmpty()
                others.drop(5).take(5).forEach { ask(drew, it) shouldBe null }
                getRequests(drew).sent.forEach { withdraw(drew, it.id) }
                ask(drew, others[10]) shouldBe JoinProblem.TOO_MANY_TODAY

                val answers = List(25) { call(drew.session, HttpMethod.Post, "$REQUESTS/search", FindUsersBody("nobody")) }
                val refused = answers.last()
                refused.status shouldBe HttpStatusCode.TooManyRequests
                refused.headers[HttpHeaders.RetryAfter]!!.toInt() shouldBeInRange 1..4
                find(others[0].session, "person1").first().id shouldBe others[1].id
            }
        }

        test("who can only watch asks and joins without a PIN") {
            integrationTest {
                val (drew, anna) = signupPeople("drew", "anna")
                ask(drew, anna, ownerPin = null) shouldBe null
                val request = getRequests(anna).received.single()
                request.problem.shouldBeNull()
                accept(anna, request.id, pin = null) shouldBe null
                val token = switchProfile(drew.session, anna.id).body<SwitchProfileResponse>().token
                switchProfile(token, drew.id).status shouldBe HttpStatusCode.OK
            }
        }

        test("joining needs a free place and an owner with a PIN, and the request stays otherwise") {
            integrationTest {
                val (drew, anna, kim, sam) = signupPeople("drew", "anna", "kimi", "samy", permission = Permission.Global)
                ask(drew, anna) shouldBe null
                val id = getRequests(anna).received.single().id
                call(drew.session, HttpMethod.Put, "/profiles/${drew.id}/pin", PinBody(null)).status shouldBe HttpStatusCode.OK
                getRequests(anna).received.single().problem shouldBe JoinProblem.OWNER_HAS_NO_PIN
                accept(anna, id) shouldBe JoinProblem.OWNER_HAS_NO_PIN
                db.fetchValue("SELECT pin_hash FROM user WHERE id = ?", anna.id.value).shouldBeNull()

                repeat(10) { createProfile(drew.session) }
                accept(anna, id) shouldBe JoinProblem.TOO_MANY_PROFILES
                ask(drew, kim) shouldBe JoinProblem.TOO_MANY_PROFILES

                val child = createProfile(kim.session)
                ask(sam, kim) shouldBe null
                val kims = getRequests(kim).received.single()
                kims.problem shouldBe JoinProblem.HAS_PROFILES
                accept(kim, kims.id) shouldBe JoinProblem.HAS_PROFILES
                call(kim.session, HttpMethod.Delete, "/profiles/$child").status shouldBe HttpStatusCode.OK
                accept(kim, kims.id) shouldBe null
                getRequests(anna).received.single().id shouldBe id

                // Who is in a household only sees why they can't join, and whose it is.
                call(anna.session, HttpMethod.Put, "/profiles/${anna.id}/pin", PinBody("9999")).status shouldBe HttpStatusCode.OK
                ask(anna, sam) shouldBe null
                call(anna.session, HttpMethod.Post, "/accounts", AddAccountBody("kimi", PASSWORD)).status shouldBe HttpStatusCode.Conflict
                val (lea, tom) = signupPeople("leah", "tomy", hasAdmin = true)
                ask(lea, tom) shouldBe null
                accept(tom, getRequests(tom).received.single().id) shouldBe null
                ask(anna, tom) shouldBe null
                getRequests(anna).sent.map { it.problem to it.household }.distinct() shouldBe listOf(null to null)
                getRequests(tom).received.single().run { problem to household } shouldBe (JoinProblem.IN_HOUSEHOLD to "leah")
            }
        }

        test("an account that is deleted or disabled takes its requests with it") {
            integrationTest {
                val (drew, anna, kim) = signupPeople("drew", "anna", "kimi")
                ask(drew, anna) shouldBe null
                ask(kim, anna) shouldBe null
                val requests = getRequests(anna).received
                db.execute("DELETE FROM user WHERE id = ?", drew.id.value)
                db.execute("UPDATE user SET disabled = 1 WHERE id = ?", kim.id.value)
                getRequests(anna).received.shouldBeEmpty()
                requests.forEach { accept(anna, it.id) shouldBe JoinProblem.NOT_FOUND }
                db.fetchValue("SELECT count(*) FROM household_request") shouldBe 1
            }
        }

        test("profiles, added accounts on a device of the household and API keys can't use any of it") {
            integrationTest {
                val (drew, anna) = signupPeople("drew", "anna")
                val child = createProfile(drew.session)
                ask(drew, anna) shouldBe null
                accept(anna, getRequests(anna).received.single().id) shouldBe null
                val childToken = switchProfile(drew.session, child).body<SwitchProfileResponse>().token
                val routes = listOf(
                    Triple(HttpMethod.Get, REQUESTS, null),
                    Triple(HttpMethod.Post, REQUESTS, AskToJoinBody(drew.id)),
                    Triple(HttpMethod.Post, "$REQUESTS/search", FindUsersBody("anna")),
                    Triple(HttpMethod.Delete, "$REQUESTS/1", null),
                    Triple(HttpMethod.Post, "$REQUESTS/1/accept", JoinHouseholdBody()),
                    Triple(HttpMethod.Post, "$REQUESTS/1/decline", DeclineToJoinBody()),
                    Triple(HttpMethod.Get, "/blocked", null),
                    Triple(HttpMethod.Delete, "/blocked/${drew.id}", null),
                    Triple(HttpMethod.Get, "/privacy", null),
                    Triple(HttpMethod.Put, "/privacy", UserPrivacy(false)),
                )

                suspend fun statuses(session: String) = routes.map { (method, path, body) -> call(session, method, path, body).status }
                statuses(childToken).distinct() shouldBe listOf(HttpStatusCode.Forbidden)
                val borrowed = switchProfile(childToken, anna.id, "5678").body<SwitchProfileResponse>().token
                statuses(borrowed).distinct() shouldBe listOf(HttpStatusCode.Forbidden)

                // Where the account has signed in, it can't ask while it's in a household.
                call(anna.session, HttpMethod.Post, "$REQUESTS/search", FindUsersBody("drew")).status shouldBe HttpStatusCode.Forbidden
                call(anna.session, HttpMethod.Post, REQUESTS, AskToJoinBody(drew.id)).status shouldBe HttpStatusCode.Forbidden

                val key = client
                    .request("/api/api-keys") {
                        method = HttpMethod.Post
                        withSession(anna.session)
                        contentType(ContentType.Application.Json)
                        setBody(CreateApiKeyBody("Script"))
                    }.body<CreateApiKeyResponse>()
                    .key
                routes.forEach { (method, path, body) ->
                    val response = client.request("/api/household$path") {
                        this.method = method
                        header(API_KEY_HEADER, key)
                        if (body != null) {
                            contentType(ContentType.Application.Json)
                            setBody(body)
                        }
                    }
                    withClue(path) { response.status.isSuccess() shouldBe false }
                }
            }
        }

        test("administrators choose how others are found") {
            integrationTest {
                val admin = signupAdmin()
                val drew = Person(signupInvited(admin, "drew"), UserId(""))
                val anna = signupInvited(admin, "anna_100%")

                suspend fun choose(value: String) =
                    client
                        .request("/api/settings/users.finding") {
                            method = HttpMethod.Put
                            withSession(admin)
                            contentType(ContentType.Application.Json)
                            setBody(SettingUpdateRequest(value))
                        }.status
                getRequests(drew).finding shouldBe FindingUsers.PART_OF_NAME
                find(drew.session, "NNA").single().id shouldBe currentUserId(anna)
                find(drew.session, "nn").single().id shouldBe currentUserId(anna)
                // Not a pattern, and not enough letters.
                listOf("%%%", "a%n", "___", "a", " a ").forEach { withClue(it) { find(drew.session, it).shouldBeEmpty() } }
                repeat(12) { signupInvited(admin, "many$it") }
                find(drew.session, "many").size shouldBe 10
                val many = signupInvited(admin, "many")
                find(drew.session, "Many").run {
                    size shouldBe 10
                    first().id shouldBe currentUserId(many)
                }

                choose("username") shouldBe HttpStatusCode.OK
                getRequests(drew).finding shouldBe FindingUsers.FULL_USERNAME
                find(drew.session, "anna").shouldBeEmpty()
                find(drew.session, "anna_100%").single().id shouldBe currentUserId(anna)

                choose("off") shouldBe HttpStatusCode.OK
                getRequests(drew).finding shouldBe FindingUsers.OFF
                find(drew.session, "anna_100%").shouldBeEmpty()
                ask(drew, Person(anna, currentUserId(anna))) shouldBe JoinProblem.NOT_FOUND
            }
        }

        test("invalid PINs are refused") {
            integrationTest {
                val (drew, anna) = signupPeople("drew", "anna")
                call(drew.session, HttpMethod.Post, REQUESTS, AskToJoinBody(anna.id, "12")).status shouldBe
                    HttpStatusCode.UnprocessableEntity
                ask(drew, anna) shouldBe null
                val id = getRequests(anna).received.single().id
                call(anna.session, HttpMethod.Post, "$REQUESTS/$id/accept", JoinHouseholdBody("abcd")).status shouldBe
                    HttpStatusCode.UnprocessableEntity
                getRequests(anna).received.single().id shouldBe id
            }
        }

        test("an account keeps everything of its own when it joins and leaves") {
            integrationTest {
                val (drew, anna) = signupPeople("drew", "anna")
                val now = Clock.System.now().toString()
                db.execute(
                    "INSERT INTO metadata (id, title, created_at, updated_at, media_kind, media_type) VALUES ('movie', 'Movie', ?, ?, 'MOVIE', 'MOVIE')",
                    now,
                    now,
                )
                val id = anna.id.value
                db.execute("INSERT INTO watched_media (user_id, metadata_id, watched_at) VALUES (?, 'movie', ?)", id, now)
                db.execute("INSERT INTO user_rating (user_id, metadata_id, rating, rated_at) VALUES (?, 'movie', 8, ?)", id, now)
                db.execute("INSERT INTO user_list (id, user_id, name, created_at) VALUES ('list', ?, 'Mine', ?)", id, now)
                db.execute(
                    "INSERT INTO media_request (user_id, remote_id, media_kind, title, episode_order, state, needs_approval, created_at) " +
                        "VALUES (?, 'remote', 'MOVIE', 'Other', '', 'OPEN', 1, ?)",
                    id,
                    now,
                )

                fun ownData() =
                    listOf("watched_media", "user_rating", "user_list", "media_request", "user_permission").associateWith { table ->
                        db.fetch("SELECT * FROM $table WHERE user_id = ?", id).formatCSV()
                    }
                val before = ownData()
                before.values.forEach { it.lines().size shouldBe 3 }

                ask(drew, anna) shouldBe null
                accept(anna, getRequests(anna).received.single().id) shouldBe null
                ownData() shouldBe before
                call(drew.session, HttpMethod.Delete, "/accounts/$id").status shouldBe HttpStatusCode.OK

                ownData() shouldBe before
                call(anna.session, HttpMethod.Get, "/profiles")
                    .body<List<Profile>>()
                    .single()
                    .addedTo
                    .shouldBeNull()
                getRequests(anna).finding.shouldNotBeNull()
            }
        }
    })

private class Person(
    val session: String,
    val id: UserId,
)

private suspend fun IntegrationTestScope.signupPeople(
    vararg names: String,
    hasAdmin: Boolean = false,
    permission: Permission = Permission.ViewCollection,
): List<Person> {
    val admin = if (hasAdmin) {
        checkNotNull(login("admin", PASSWORD).headers[SESSION_HEADER])
    } else {
        signupAdmin()
    }
    return names.map { name -> signupInvited(admin, name, permission).let { Person(it, currentUserId(it)) } }
}

private suspend fun IntegrationTestScope.call(
    session: String,
    method: HttpMethod,
    path: String,
    body: Any? = null,
): HttpResponse =
    client.request("/api/household$path") {
        this.method = method
        withSession(session)
        if (body != null) {
            contentType(ContentType.Application.Json)
            setBody(body)
        }
    }

private suspend fun IntegrationTestScope.find(
    session: String,
    name: String,
): List<UserPublic> = call(session, HttpMethod.Post, "$REQUESTS/search", FindUsersBody(name)).body()

private suspend fun HttpResponse.problem(): JoinProblem? = if (status.isSuccess()) null else body<JoinRequestError>().problem

private suspend fun IntegrationTestScope.ask(
    owner: Person,
    other: Person,
    ownerPin: String? = OWNER_PIN,
): JoinProblem? = call(owner.session, HttpMethod.Post, REQUESTS, AskToJoinBody(other.id, ownerPin)).problem()

private suspend fun IntegrationTestScope.getRequests(person: Person): JoinRequestsResponse =
    call(person.session, HttpMethod.Get, REQUESTS).body()

private suspend fun IntegrationTestScope.accept(
    person: Person,
    id: Int,
    pin: String? = "5678",
): JoinProblem? = call(person.session, HttpMethod.Post, "$REQUESTS/$id/accept", JoinHouseholdBody(pin)).problem()

private suspend fun IntegrationTestScope.decline(
    person: Person,
    id: Int,
    block: Boolean = false,
): HttpStatusCode = call(person.session, HttpMethod.Post, "$REQUESTS/$id/decline", DeclineToJoinBody(block)).status

private suspend fun IntegrationTestScope.withdraw(
    person: Person,
    id: Int,
): HttpStatusCode = call(person.session, HttpMethod.Delete, "$REQUESTS/$id").status
