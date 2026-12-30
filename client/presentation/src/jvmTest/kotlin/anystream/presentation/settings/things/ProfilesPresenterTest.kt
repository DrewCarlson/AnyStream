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
package anystream.presentation.settings.things

import anystream.client.json
import anystream.models.AvatarColor
import anystream.models.ContentAccess
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.AddAccountBody
import anystream.models.api.AskToJoinBody
import anystream.models.api.CreateSessionResponse
import anystream.models.api.DeclineToJoinBody
import anystream.models.api.FindUsersBody
import anystream.models.api.FindingUsers
import anystream.models.api.HouseholdError
import anystream.models.api.JoinHouseholdBody
import anystream.models.api.JoinProblem
import anystream.models.api.JoinRequest
import anystream.models.api.JoinRequestError
import anystream.models.api.JoinRequestsResponse
import anystream.models.api.PinBody
import anystream.models.api.Profile
import anystream.models.api.ProfileBody
import anystream.models.api.ViewingDay
import anystream.models.api.ViewingLimits
import anystream.models.api.ViewingTime
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingInput
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.serialization.encodeToString
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

private const val PROFILES = "/api/household/profiles"
private const val ACCOUNTS = "/api/household/accounts"
private const val REQUESTS = "/api/household/requests"
private val REQUESTED_AT = Instant.parse("2026-12-29T10:00:00Z")
private const val CHILD = "$PROFILES/child"
private const val VIEWING = "$CHILD/viewing-time"

class ProfilesPresenterTest :
    FunSpec({
        fun profile(
            id: String,
            isManaged: Boolean = false,
            hasPin: Boolean = false,
            limits: ContentAccess? = null,
            addedTo: String? = null,
            needsPin: Boolean? = null,
        ) = Profile(
            user = UserPublic(UserId(id), id, id.replaceFirstChar(Char::uppercase), isManaged = isManaged),
            hasPin = hasPin,
            limits = limits,
            addedTo = addedTo,
            needsPin = needsPin,
        )
        val owner = profile("user", hasPin = true)
        val child = profile("child", isManaged = true, limits = ContentAccess(maxAge = 6))
        val unlimited = ViewingTime(ViewingLimits(timeZone = "Europe/Berlin"), "Europe/Berlin", watchedMinutes = 0)

        fun server(
            vararg profiles: Profile,
            viewingTime: ViewingTime = unlimited,
        ) = FakeServer().apply {
            answer(PROFILES, profiles.toList())
            answer(VIEWING, viewingTime)
        }

        fun FakeServer.presenter() = ProfilesPresenter(client(), SettingFormPresenter(), StepsPresenter())

        fun FakeServer.answerAdded(profile: Profile) {
            val list = bodies.getValue(PROFILES)
            bodies[PROFILES] = { if (requests.last().method == HttpMethod.Post) json.encodeToString(profile) else list() }
        }

        test("only the owner changes the profiles of others") {
            val kim = profile("kim", addedTo = "User")
            showThings(server(owner, child, kim).presenter()) {
                val model = await { it.items != null }
                model.item("child").canOpen shouldBe true
                model.item("user").actions.shouldBeEmpty()
                model.item("kim").actions.map { it.title } shouldContainExactly listOf("Remove from this household")
                model.add?.isEnabled shouldBe true
            }
            showThings(server(profile("user", addedTo = "Kim"), child).presenter()) {
                val model = await { it.items != null }
                model.add.shouldBeNull()
                model.item("child").canOpen shouldBe false
                model.item("user").actions.map { it.title } shouldContainExactly listOf("Leave this household")
            }
        }

        test("no more than ten can be added") {
            val profiles = List(10) { profile("child$it", isManaged = true) }
            showThings(server(owner, *profiles.toTypedArray()).presenter()) {
                val add = await { it.items != null }.add.shouldNotBeNull()
                add.isEnabled shouldBe false
                add.help shouldBe "You can have up to 10 profiles."
                add.onRun()
                openId.shouldBeNull()
            }
        }

        test("the own profile has a name, a color and a PIN that stays") {
            showThings(server(owner, child).presenter(), openId = "user") {
                val page = awaitPage()
                page.topics shouldContainExactly listOf("name", "pin")
                page.topic("pin").onOpen()
                val row = awaitForm().row("pin")
                row.onEdit(SettingInput.Default)
                awaitForm { it.hasChanges }.onSave()
                awaitForm { it.row("pin").error != null }
            }
        }

        test("who can only watch removes their own PIN") {
            val server = server(profile("user", hasPin = true, needsPin = false), child)
            server.bodies["$PROFILES/user/pin"] = { "" }
            showThings(server.presenter(), openId = "user") {
                awaitPage().topic("pin").onOpen()
                awaitForm().row("pin").onEdit(SettingInput.Default)
                awaitForm { it.hasChanges }.onSave()
                await { it.open?.form == null }
            }
            server
                .sent<PinBody>(HttpMethod.Put, "$PROFILES/user/pin")
                .single()
                .pin
                .shouldBeNull()
        }

        test("a name is saved with the color, and nothing else is sent") {
            val server = server(owner, child)
            server.bodies[CHILD] = { "" }
            showThings(server.presenter(), openId = "child") {
                awaitPage().topic("name").onOpen()
                enter("name", "Robin")
                enter("color", "#2b7a35")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            val body = server.sent<ProfileBody>(HttpMethod.Put, CHILD).single()
            body.name shouldBe "Robin"
            body.avatarColor shouldBe AvatarColor.GREEN
            body.access.shouldBeNull()
            server.requests.count { it.method != HttpMethod.Get } shouldBe 1
        }

        test("days with the same rule are in two rows, until each has its own") {
            val server = server(owner, child)
            showThings(server.presenter(), openId = "child") {
                val page = awaitPage { "weekdays" in it.topics }
                page.topics shouldNotContain "day-0"
                page.rows
                    .filterIsInstance<ThingRow.Run>()
                    .map { it.action }
                    .run("split-days")
                val days = awaitPage { "day-0" in it.topics }
                days.topics shouldNotContain "weekdays"
                days.topic("day-0").onOpen()
                // The same rule goes for all of them until now.
                enter("also-for", "day-1")
                enter("day-0.until", "1200")
                val saved = ViewingLimits(
                    days = List(7) { if (it < 2) ViewingDay(untilMinute = 1200) else ViewingDay() },
                    timeZone = "Europe/Berlin",
                )
                server.answer(VIEWING, unlimited.copy(limits = saved))
                awaitForm().onSave()
                awaitPage { it.form == null && it.topic("day-1").text != it.topic("day-2").text }
                server.sent<ViewingLimits>(HttpMethod.Put, VIEWING).single() shouldBe saved
            }
        }

        test("an end before the start is wrong") {
            val server = server(owner, child)
            showThings(server.presenter(), openId = "child") {
                awaitPage { "weekend" in it.topics }.topic("weekend").onOpen()
                enter("weekend.from", "1200")
                enter("weekend.until", "600")
                awaitForm().onSave()
                awaitForm { it.row("weekend.until").error != null }
            }
            server.count(HttpMethod.Put, VIEWING) shouldBe 0
        }

        test("more time for today is only offered when it is limited") {
            showThings(server(owner, child).presenter(), openId = "child") {
                awaitPage { "weekdays" in it.topics }.runs() shouldNotContain "extra-15"
            }
            val server = server(owner, child, viewingTime = unlimited.copy(minutesLeft = 5))
            server.answer("$VIEWING/extra", unlimited.copy(minutesLeft = 20))
            showThings(server.presenter(), openId = "child") {
                val page = awaitPage { "weekdays" in it.topics }
                page.runs() shouldContain "extra-15"
                server.answer(VIEWING, unlimited.copy(minutesLeft = 20))
                page.rows
                    .filterIsInstance<ThingRow.Run>()
                    .map { it.action }
                    .run("extra-15")
                await { server.count(HttpMethod.Post, "$VIEWING/extra") == 1 }
            }
        }

        test("the web form of a profile sends the PIN last") {
            val server = server(owner, child)
            server.bodies[CHILD] = { "" }
            server.bodies["$CHILD/pin"] = { "" }
            showThings(server.presenter(), openId = "child", isOneForm = true) {
                awaitForm { form -> form.rows.any { it.id == "day-6.until" } }
                enter("name", "Robin")
                enter("pin", "12")
                awaitForm().onSave()
                awaitForm { it.row("pin").error != null }.row("pin").error shouldBe "Enter 4 to 8 digits"
                enter("pin", "1234")
                awaitForm().onSave()
                await { it.open == null }
            }
            val changes = server.requests.filter { it.method == HttpMethod.Put }.map { it.url.encodedPath }
            changes shouldContainExactly listOf(CHILD, "$CHILD/pin")
            server.sent<PinBody>(HttpMethod.Put, "$CHILD/pin").single().pin shouldBe "1234"
        }

        test("the web form has a table with the days") {
            val server = server(owner, child)
            showThings(server.presenter(), openId = "child", isOneForm = true) {
                val form = awaitForm { form -> form.sections.any { it.table != null } }
                val table = form.sections.firstNotNullOf { it.table }
                table.columns shouldContainExactly listOf("Time per day", "From", "Until")
                table.lines.map { it.title }.run {
                    size shouldBe 7
                    first() shouldBe "Monday"
                }
                val ids = form.rows.map { it.id }
                table.lines.flatMap { it.ids }.forEach { ids shouldContain it }
            }
        }

        test("a new profile asks for the own PIN when there is none") {
            val server = server(profile("user"))
            server.answerAdded(child)
            showThings(server.presenter(), openId = NEW_THING) {
                awaitSteps { it.count == 4 }.form.onSave()
                answer("name", "Robin")
                answer("own-pin", "4321")
                answer("age", "6")
                await { it.steps == null }
                openId.shouldBeNull()
            }
            val body = server.sent<ProfileBody>(HttpMethod.Post, PROFILES).single()
            body.name shouldBe "Robin"
            body.ownerPin shouldBe "4321"
            body.access shouldBe ContentAccess(maxAge = 6)
        }

        test("who can only watch isn't asked for a PIN") {
            val server = server(profile("user", needsPin = false))
            showThings(server.presenter(), openId = NEW_THING) {
                awaitSteps { it.count == 3 }
            }
        }

        test("an account is only asked for a PIN and a code when it needs them") {
            val server = server(owner)

            fun refuse(error: HouseholdError) {
                server.answer(ACCOUNTS, error)
                server.statuses[ACCOUNTS] = HttpStatusCode.PreconditionFailed
            }
            showThings(server.presenter(), openId = NEW_THING) {
                awaitSteps()
                answer("who", "account")
                awaitSteps { it.index == 1 }.form.rows.map { it.id } shouldContainExactly listOf("username", "password")
                fill("username", "kim")
                refuse(
                    HouseholdError(
                        HouseholdError.Reason.LOGIN_REFUSED,
                        CreateSessionResponse.Error(codeError = CreateSessionResponse.CodeError.REQUIRED),
                    ),
                )
                answer("password", "secret")
                fill("code", "123456")
                refuse(HouseholdError(HouseholdError.Reason.PIN_REQUIRED))
                awaitSteps().form.onSave()
                fill("pin", "1234")
                server.answer(ACCOUNTS, profile("kim", addedTo = "User"))
                server.statuses.remove(ACCOUNTS)
                awaitSteps().form.onSave()
                await { it.steps == null }
            }
            val bodies = server.sent<AddAccountBody>(HttpMethod.Post, ACCOUNTS)
            bodies.map { it.code } shouldContainExactly listOf(null, "123456", "123456")
            bodies.map { it.pin } shouldContainExactly listOf(null, null, "1234")
        }

        val anna = UserPublic(UserId("anna"), "anna", "Anna")
        val drew = UserPublic(UserId("drew"), "drew", "Drew")

        fun FakeServer.answerRequests(
            received: List<JoinRequest> = emptyList(),
            sent: List<JoinRequest> = emptyList(),
            finding: FindingUsers? = FindingUsers.FULL_USERNAME,
        ) = answer(REQUESTS, JoinRequestsResponse(received, sent, emptyList(), finding))

        suspend fun ShownThings.awaitStepForm(isExpected: (SettingFormModel) -> Boolean) = awaitSteps { isExpected(it.form) }.form

        fun ThingsModel.whoOptions() =
            (steps?.form?.row("who")?.control as? SettingControl.Choice)?.options.orEmpty().map { it.value to it.title }

        test("somebody with an account is searched and asked in steps") {
            val server = server(profile("user"))
            server.answerRequests()
            server.answer("$REQUESTS/search", listOf(anna))
            showThings(server.presenter(), openId = NEW_THING) {
                await { it.whoOptions().size == 3 }.whoOptions() shouldContainExactly listOf(
                    "profile" to "Someone without an account",
                    "ask" to "Someone with an account",
                    "account" to "Someone who signs in here",
                )
                answer("who", "ask")
                answer("own-pin", "4321")
                awaitSteps { it.index == 2 }.mainText shouldBe "Search"
                answer("find", " anna ")
                val step = awaitSteps { it.index == 3 }
                step.mainText shouldBe "Ask to join"
                step.count shouldBe 4
                val choice = step.form.row("person").control as SettingControl.Choice
                choice.selected shouldBe "anna"
                choice.people shouldBe mapOf("anna" to anna)
                step.form.onSave()
                await { it.steps == null }
            }
            server.sent<FindUsersBody>(HttpMethod.Post, "$REQUESTS/search").single().name shouldBe "anna"
            server.sent<AskToJoinBody>(HttpMethod.Post, REQUESTS).single().run { userId to ownerPin } shouldBe (anna.id to "4321")
        }

        test("on the web the same form first searches and then asks") {
            val server = server(owner)
            server.answerRequests(finding = FindingUsers.PART_OF_NAME)
            server.answer("$REQUESTS/search", emptyList<UserPublic>())
            showThings(server.presenter(), openId = NEW_THING, isOneForm = true) {
                await { it.whoOptions().size == 3 }
                fill("who", "ask")
                fill("find", "a")
                awaitSteps { it.mainText == "Search" }.form.onSave()
                awaitStepForm { it.row("find").error != null }.row("find").error shouldBe "Enter at least 2 letters."
                fill("find", "ann")
                awaitSteps().form.onSave()
                awaitSteps { it.problem != null }.problem?.text shouldBe "No user found"
                val annika = UserPublic(UserId("annika"), "annika", "Annika")
                server.answer("$REQUESTS/search", listOf(anna, annika))
                fill("find", "anni")
                awaitSteps().form.onSave()
                val found = awaitSteps { it.mainText == "Ask to join" }
                found.form.rows.map { it.id } shouldContainExactly listOf("who", "find", "person")
                found.form.onSave()
                awaitStepForm { it.row("person").error != null }.row("person").error shouldBe "Choose a person."
                fill("person", "annika")
                // Another name needs another search.
                fill("find", "anna")
                awaitSteps { it.mainText == "Search" }.form.rows.map { it.id } shouldContainExactly listOf("who", "find")
                fill("find", "anni")
                awaitSteps { it.mainText == "Ask to join" }.form.onSave()
                await { it.steps == null }
            }
            server
                .sent<AskToJoinBody>(HttpMethod.Post, REQUESTS)
                .single()
                .userId.value shouldBe "annika"
        }

        test("a refusal is told, and the answers stay") {
            val server = server(owner)
            server.answerRequests()
            server.answer("$REQUESTS/search", listOf(anna))
            showThings(server.presenter(), openId = NEW_THING) {
                await { it.whoOptions().size == 3 }
                answer("who", "ask")
                answer("find", "anna")
                val step = awaitSteps { it.index == 2 }
                server.answer(REQUESTS, JoinRequestError(JoinProblem.TOO_MANY_REQUESTS))
                server.statuses[REQUESTS] = HttpStatusCode.Conflict
                step.form.onSave()
                awaitSteps { it.problem != null }.problem?.text shouldBe
                    "Wait for the answers to your other requests, or withdraw one."
            }
        }

        test("without the search there is only signing in here") {
            listOf<FakeServer.() -> Unit>(
                { missing += REQUESTS },
                { answerRequests(finding = FindingUsers.OFF) },
                { answerRequests(finding = null) },
            ).forEach { prepare ->
                showThings(server(owner).apply(prepare).presenter(), openId = NEW_THING) {
                    await { it.whoOptions().isNotEmpty() }.whoOptions() shouldContainExactly
                        listOf("profile" to "Someone without an account", "account" to "Someone with an account")
                }
            }
        }

        test("own requests are in the list and can be withdrawn while they wait") {
            val server = server(owner)
            val waiting = JoinRequest(1, anna, REQUESTED_AT)
            val declined = JoinRequest(2, drew, REQUESTED_AT, decidedAt = REQUESTED_AT, canAskAgainAt = REQUESTED_AT + 7.days)
            server.answerRequests(sent = listOf(waiting, declined))
            server.bodies["$REQUESTS/1"] = { "" }
            showThings(server.presenter()) {
                val model = await { it.items?.size == 3 }
                model.item("request-1").text shouldBe "Waiting for an answer"
                model.item("request-2").text.shouldNotBeNull() shouldStartWith "Declined · You can ask again on "
                model.item("request-2").actions.shouldBeEmpty()
                server.answerRequests(sent = listOf(declined))
                model.item("request-1").actions.single().run {
                    title shouldBe "Withdraw"
                    onRun()
                }
                await { it.items?.size == 2 }
            }
            server.count(HttpMethod.Delete, "$REQUESTS/1") shouldBe 1
        }

        test("joining asks for a PIN when the account has none") {
            val server = server(profile("user"))
            server.answerRequests(received = listOf(JoinRequest(1, drew, REQUESTED_AT)))
            server.bodies["$REQUESTS/1/accept"] = { "" }
            showThings(server.presenter()) {
                await { it.items?.size == 2 }.items?.first()?.text shouldBe "Asks you to join their household"
            }
            showThings(server.presenter(), openId = "request-1") {
                val page = awaitPage()
                page.title shouldBe "Drew asks you to join their household"
                page.runs() shouldContainExactly listOf("join", "decline", "block")
                page.run("join")
                val step = awaitSteps { it.mainText == "Join" }
                step.onClose()
                awaitPage().run("join")
                answer("pin", "5678")
                await { it.open == null && it.steps == null }.feedback?.text shouldBe "You joined Drew's household"
                openId.shouldBeNull()
            }
            server.sent<JoinHouseholdBody>(HttpMethod.Post, "$REQUESTS/1/accept").single().pin shouldBe "5678"
        }

        test("who can only watch joins without a PIN") {
            val server = server(profile("user", needsPin = false))
            server.answerRequests(received = listOf(JoinRequest(1, drew, REQUESTED_AT)))
            server.bodies["$REQUESTS/1/accept"] = { "" }
            showThings(server.presenter(), openId = "request-1") {
                awaitPage().run("join")
                await { it.open == null && it.steps == null }.feedback?.text shouldBe "You joined Drew's household"
            }
        }

        test("joining with a PIN is a single press, and a refusal leaves the page open") {
            val server = server(owner)
            server.answerRequests(received = listOf(JoinRequest(1, drew, REQUESTED_AT)))
            server.answer("$REQUESTS/1/accept", JoinRequestError(JoinProblem.TOO_MANY_PROFILES))
            server.statuses["$REQUESTS/1/accept"] = HttpStatusCode.Conflict
            showThings(server.presenter(), openId = "request-1", isOneForm = true) {
                awaitPage().actions.run("join")
                await { it.feedback != null }.feedback?.text shouldBe "Drew's household is full."
                openId shouldBe "request-1"
            }
            server
                .sent<JoinHouseholdBody>(HttpMethod.Post, "$REQUESTS/1/accept")
                .single()
                .pin
                .shouldBeNull()
        }

        test("who can't join is told why instead of the button") {
            val server = server(owner, child)
            val request = JoinRequest(1, drew, REQUESTED_AT, problem = JoinProblem.IN_HOUSEHOLD, household = "Sam")
            server.answerRequests(received = listOf(request))
            showThings(server.presenter(), openId = "request-1") {
                val page = awaitPage()
                page.warning shouldBe "You're already in Sam's household. Leave it first to join this one."
                page.runs() shouldContainExactly listOf("decline", "block")
            }
        }

        test("blocking asks first and declines") {
            val server = server(owner)
            server.answerRequests(received = listOf(JoinRequest(1, drew, REQUESTED_AT)))
            server.bodies["$REQUESTS/1/decline"] = { "" }
            showThings(server.presenter(), openId = "request-1") {
                awaitPage().run("block")
                awaitPage { it.question != null }.question?.title shouldBe "Block Drew?"
                server.count(HttpMethod.Post, "$REQUESTS/1/decline") shouldBe 0
                server.answerRequests()
                confirm()
                await { it.open == null }.feedback?.text shouldBe "Drew blocked"
            }
            server.sent<DeclineToJoinBody>(HttpMethod.Post, "$REQUESTS/1/decline").single().block shouldBe true
        }

        test("a request that was withdrawn meanwhile leads back to the list") {
            val server = server(owner)
            server.answerRequests()
            showThings(server.presenter(), openId = "request-1") {
                await { openId == null }.feedback?.text shouldBe "This request is no longer open."
            }
        }

        test("blocked users are only a list while there are some") {
            val server = FakeServer().apply {
                answer("/api/household/blocked", listOf(drew))
                bodies["/api/household/blocked/drew"] = { "" }
            }
            showThings(BlockedUsersPresenter(server.client())) {
                val model = await { it.items?.size == 1 }
                model.isForbidden shouldBe false
                server.answer("/api/household/blocked", emptyList<UserPublic>())
                model
                    .item("drew")
                    .actions
                    .single()
                    .onRun()
                await { it.items?.isEmpty() == true }.isForbidden shouldBe true
            }
            server.count(HttpMethod.Delete, "/api/household/blocked/drew") shouldBe 1
        }

        test("deleting a profile asks first") {
            val server = server(owner, child)
            server.bodies[CHILD] = { "" }
            showThings(server.presenter(), openId = "child") {
                awaitPage().actions.run("delete")
                awaitPage { it.question != null }.question?.title shouldBe "Delete Child?"
                server.answer(PROFILES, listOf(owner))
                confirm()
                await { it.items?.size == 1 && it.open == null }
            }
            server.count(HttpMethod.Delete, CHILD) shouldBe 1
        }
    })

private fun ThingPage.run(id: String) = rows.filterIsInstance<ThingRow.Run>().map { it.action }.run(id)

private fun ThingPage.runs(): List<String> = rows.filterIsInstance<ThingRow.Run>().map { it.action.id }
