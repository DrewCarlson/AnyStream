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

import anystream.models.AuthSource
import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.UserStreamLimits
import anystream.models.api.ChangeUserError
import anystream.models.api.CreateInviteBody
import anystream.models.api.Invite
import anystream.models.api.InviteExpiry
import anystream.models.api.InviteLimits
import anystream.models.api.InviteOptions
import anystream.models.api.InvitedUser
import anystream.models.api.ManagedUser
import anystream.presentation.FakeServer
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingInput
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private const val USERS = "/api/users/admin"
private const val INVITES = "/api/users/invite"
private const val OPTIONS = "/api/users/invite/options"
private const val KIM = "/api/users/kim"
private const val SECRET = "invite-secret"

class UsersPresenterTest :
    FunSpec({
        fun user(
            id: String,
            permission: Permission = Permission.ViewCollection,
            access: ContentAccess = ContentAccess.All,
            limits: UserStreamLimits = UserStreamLimits(),
            isDisabled: Boolean = false,
            hasTwoStepLogin: Boolean = false,
            managedBy: UserId? = null,
            authSource: AuthSource = AuthSource.INTERNAL,
        ) = ManagedUser(
            user = UserPublic(UserId(id), id, id.replaceFirstChar(Char::uppercase)),
            permissions = setOf(permission),
            authSource = authSource,
            isDisabled = isDisabled,
            createdAt = Clock.System.now(),
            access = access,
            managedBy = managedBy,
            limits = limits,
            hasTwoStepLogin = hasTwoStepLogin,
        )
        val own = user("user", Permission.Global)

        fun server(
            vararg users: ManagedUser,
            invites: List<Invite> = emptyList(),
        ) = FakeServer().apply {
            answer(USERS, users.toList())
            answer(INVITES, invites)
            missing += OPTIONS
        }

        fun FakeServer.presenter() = UsersPresenter(client(), SettingFormPresenter(), StepsPresenter())

        test("the list has everyone and the invites, without their secrets") {
            val invite = Invite(SECRET, setOf(Permission.ViewCollection), UserId("user"), Clock.System.now() + 2.days + 1.hours)
            showThings(server(own, user("kim", isDisabled = true), invites = listOf(invite)).presenter()) {
                val model = await { it.items != null }
                model.item("user").text shouldBe "Administrator"
                model.item("user").actions.shouldBeEmpty()
                model.item("kim").text shouldBe "Disabled · Watch"
                model.item("kim").state shouldBe ThingState.OFF
                val item = model.items.shouldNotBeNull().last()
                item.title shouldBe "Invite"
                item.text shouldBe "Watch · Expires in 2 days"
                item.id shouldNotContain SECRET
                openId = item.id
                val page = awaitPage()
                page.rows
                    .filterIsInstance<ThingRow.Link>()
                    .single()
                    .url shouldContain SECRET
                await().toString() shouldNotContain SECRET
            }
        }

        test("the own account can't be changed here") {
            showThings(server(own).presenter(), openId = "user") {
                val page = awaitPage()
                page.topics.shouldBeEmpty()
                page.actions.shouldBeEmpty()
                page.form.shouldBeNull()
            }
        }

        test("a topic only sends its own part") {
            val server = server(own, user("kim", access = ContentAccess(maxAge = 12)))
            server.bodies["$KIM/access"] = { "" }
            showThings(server.presenter(), openId = "kim") {
                val page = awaitPage()
                page.topics shouldContainAll listOf("permissions", "libraries", "age", "streams", "bandwidth", "password")
                page.topic("age").onOpen()
                enter("age", "16")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            server.sent<ContentAccess>(HttpMethod.Put, "$KIM/access") shouldBe listOf(ContentAccess(maxAge = 16))
            server.requests.count { it.method != HttpMethod.Get } shouldBe 1
        }

        test("choosing each library doesn't include those that are added later") {
            val movies = Library(LibraryId("movies"), MediaKind.MOVIE, "Movies")
            val shows = Library(LibraryId("shows"), MediaKind.TV, "Shows")
            val server = server(own, user("kim", access = ContentAccess(setOf(movies.id))))
            server.libraries = listOf(movies, shows)
            server.bodies["$KIM/access"] = { "" }
            showThings(server.presenter(), openId = "kim") {
                awaitPage().topic("libraries").onOpen()
                awaitForm().title shouldBe "Libraries"
                enter("libraries", "movies", "shows")
                awaitForm().onSave()
                awaitPage { it.form == null }.topic("libraries").onOpen()
                enter("all-libraries", "true")
                awaitForm().rows.map { it.id } shouldBe listOf("all-libraries")
                awaitForm().onSave()
                awaitPage { it.form == null }
            }
            server.sent<ContentAccess>(HttpMethod.Put, "$KIM/access") shouldBe
                listOf(ContentAccess(setOf(movies.id, shows.id)), ContentAccess.All)
        }

        test("who can see everything has no limits to what they see") {
            showThings(server(own, user("kim", Permission.ManageCollection)).presenter(), openId = "kim") {
                val page = awaitPage()
                page.topics shouldNotContain "libraries"
                page.rows shouldContain ThingRow.Info(null, SEES_EVERYTHING)
            }
        }

        test("the web form doesn't ask what somebody can see who sees everything by their identity provider") {
            val manager = user("kim", Permission.ManageCollection, authSource = AuthSource.OIDC)
            showThings(server(own, manager).presenter(), openId = "kim", isOneForm = true) {
                val rows = awaitForm().rows.map { it.id }
                rows shouldNotContain "all-libraries"
                rows shouldNotContain "age"
                rows shouldContain "streams"
            }

            val server = server(own, user("kim", access = ContentAccess(maxAge = 12), authSource = AuthSource.OIDC))
            server.bodies["$KIM/access"] = { "" }
            showThings(server.presenter(), openId = "kim", isOneForm = true) {
                enter("age", "16")
                awaitForm().onSave()
                await { it.open == null }
            }
            server.sent<ContentAccess>(HttpMethod.Put, "$KIM/access") shouldBe listOf(ContentAccess(maxAge = 16))

            showThings(server(own, user("kim")).presenter(), openId = "kim", isOneForm = true) {
                awaitForm().rows.map { it.id } shouldContain "age"
                enter("admin", "true")
                awaitForm().rows.map { it.id } shouldNotContain "age"
            }
        }

        test("the web form stops at the part that fails and doesn't send the others again") {
            val server = server(own, user("kim", access = ContentAccess(maxAge = 12)))
            server.bodies["$KIM/access"] = {
                // The list is loaded again after each try.
                server.answer(USERS, listOf(own, user("kim", access = ContentAccess(maxAge = 16))))
                ""
            }
            server.bodies["$KIM/limits"] = { "" }
            server.statuses["$KIM/limits"] = HttpStatusCode.InternalServerError
            showThings(server.presenter(), openId = "kim", isOneForm = true) {
                enter("age", "16")
                val form = awaitForm()
                form.row("streams").onEdit(SettingInput.Amounts(SettingAmount("2")))
                awaitForm { it !== form }.onSave()
                awaitForm { it.error != null }.error shouldBe "The limits weren't saved. Try again."
                server.statuses.remove("$KIM/limits")
                awaitForm { !it.isBusy }.onSave()
                await { it.open == null }
            }
            server.count(HttpMethod.Put, "$KIM/access") shouldBe 1
            server.sent<UserStreamLimits>(HttpMethod.Put, "$KIM/limits").last() shouldBe UserStreamLimits(maxStreams = 2)
        }

        test("a bandwidth that wasn't changed stays exact") {
            val limits = UserStreamLimits(maxStreams = 2, maxBitrate = 3_456_789)
            val server = server(own, user("kim", limits = limits))
            server.bodies["$KIM/limits"] = { "" }
            showThings(server.presenter(), openId = "kim") {
                awaitPage().switch("transcoding").onChange(false)
                await { server.count(HttpMethod.Put, "$KIM/limits") == 1 }
            }
            server.sent<UserStreamLimits>(HttpMethod.Put, "$KIM/limits").single() shouldBe limits.copy(allowsEncoding = false)
        }

        test("the last administrator keeps their permissions") {
            val server = server(own, user("kim", Permission.Global))
            server.answer("$KIM/permissions", ChangeUserError(ChangeUserError.Reason.LAST_ADMIN))
            server.statuses["$KIM/permissions"] = HttpStatusCode.Conflict
            showThings(server.presenter(), openId = "kim") {
                awaitPage().topic("permissions").onOpen()
                enter("admin", "false")
                awaitForm().onSave()
                // Somebody without any permission can't do anything.
                awaitForm { it.row("watch").error != null }.row("watch").error shouldBe "Choose at least one permission"
                enter("watch", "true")
                awaitForm().onSave()
                awaitForm { it.row("admin").error != null }
            }
            server.sent<Set<Permission>>(HttpMethod.Put, "$KIM/permissions").single() shouldBe setOf(Permission.ViewCollection)
        }

        test("disabling asks first, enabling doesn't") {
            val server = server(own, user("kim"))
            server.bodies["$KIM/disabled"] = { "" }
            showThings(server.presenter(), openId = "kim") {
                awaitPage().switch("disabled").onChange(true)
                awaitPage { it.question != null }.question?.title shouldBe "Disable Kim?"
                server.count(HttpMethod.Put, "$KIM/disabled") shouldBe 0
                server.answer(USERS, listOf(own, user("kim", isDisabled = true)))
                confirm()
                awaitPage { it.switch("disabled").isOn && it.question == null }.switch("disabled").onChange(false)
                await { server.count(HttpMethod.Put, "$KIM/disabled") == 2 }.open?.question.shouldBeNull()
            }
        }

        test("two-step login is only offered when it is on") {
            showThings(server(own, user("kim"), user("ana", hasTwoStepLogin = true)).presenter()) {
                val model = await { it.items != null }
                model.item("kim").actions.map { it.id } shouldNotContain "two-step"
                model.item("ana").actions.run("two-step")
                awaitPage { it.question != null }.question?.title shouldBe "Turn off two-step login for Ana?"
            }
        }

        test("deleting a user names their profiles") {
            val server = server(own, user("kim"), user("child", managedBy = UserId("kim")))
            server.bodies[KIM] = { "" }
            showThings(server.presenter(), openId = "kim") {
                awaitPage().actions.run("delete")
                awaitPage { it.question != null }.question?.text.orEmpty() shouldContain "Their profiles are deleted as well."
                server.answer(USERS, listOf(own))
                confirm()
                await { it.items?.size == 1 && it.open == null }
                openId.shouldBeNull()
            }
            server.count(HttpMethod.Delete, KIM) shouldBe 1
        }

        test("an invite asks what they can see only when there are limits") {
            val server = server(own)
            val list = server.bodies.getValue(INVITES)
            server.answer(INVITES, Invite(SECRET, setOf(Permission.ViewCollection), UserId("user")))
            val created = server.bodies.getValue(INVITES)
            server.bodies[INVITES] = { if (server.requests.last().method == HttpMethod.Post) created() else list() }
            showThings(server.presenter(), openId = NEW_THING) {
                await { it.items != null }
                awaitSteps { it.count == 2 }
                fill("admin", "true")
                awaitSteps { it.count == 1 }.mainText shouldBe "Create invite"
                fill("admin", "false")
                awaitSteps { it.count == 2 }.form.onSave()
                fill("all-libraries", "false")
                fill("libraries", "movies")
                answer("age", "12")
                val end = awaitSteps { it.end != null }.end.shouldNotBeNull()
                end.title shouldBe "Invite created"
                end.hasQr shouldBe true
                end.link.orEmpty() shouldContain SECRET
                await().toString() shouldNotContain SECRET
            }
            val body = server.sent<CreateInviteBody>(HttpMethod.Post, INVITES).single()
            body.permissions shouldBe setOf(Permission.ViewCollection)
            body.access shouldBe ContentAccess(libraryIds = setOf(LibraryId("movies")), maxAge = 12)
            body.access.allowsLibrary(LibraryId("new")) shouldBe false
        }

        val options = InviteOptions(
            viewers = InviteLimits(1000, allowsAnyUses = true, minSeconds = 3600, maxSeconds = 315_360_000, allowsNever = true),
            others = InviteLimits(1, allowsAnyUses = false, minSeconds = 3600, maxSeconds = 2_592_000, allowsNever = false),
            defaultSeconds = 604_800,
        )

        fun FakeServer.createsInvites() {
            missing -= OPTIONS
            answer(OPTIONS, options)
            val list = bodies.getValue(INVITES)
            answer(INVITES, Invite(SECRET, setOf(Permission.ViewCollection), UserId("user"), name = "Family", maxUses = null))
            val created = bodies.getValue(INVITES)
            bodies[INVITES] = { if (requests.last().method == HttpMethod.Post) created() else list() }
        }

        test("an invite can be for everybody and forever, which is explained") {
            val server = server(own)
            server.createsInvites()
            showThings(server.presenter(), openId = NEW_THING, isOneForm = true) {
                await { it.items != null }
                awaitSteps { steps -> steps.form.rows.any { it.id == "invite-accounts" } }
                    .form
                    .row("invite-expiry")
                    .text shouldBe "7 days"
                fill("invite-accounts", "0")
                fill("invite-expiry", "0")
                fill("invite-name", " Family ")
                val form = awaitSteps { it.form.row("invite-accounts").help != null }.form
                form.row("invite-accounts").help shouldBe "Everyone who has this link can create an account."
                form.row("invite-expiry").help.shouldBeNull()
                form.onSave()
                awaitSteps { it.end != null }.end?.link.orEmpty() shouldContain SECRET
            }
            val body = server.sent<CreateInviteBody>(HttpMethod.Post, INVITES).single()
            body shouldBe CreateInviteBody(setOf(Permission.ViewCollection), name = "Family", maxUses = null, expiry = InviteExpiry.Never)
        }

        test("an invite for an administrator is for one account and expires") {
            val server = server(own)
            server.createsInvites()
            showThings(server.presenter(), openId = NEW_THING, isOneForm = true) {
                await { it.items != null }
                fill("invite-accounts", "10")
                fill("invite-expiry", "0")
                fill("admin", "true")
                val steps = awaitSteps { steps -> steps.form.rows.none { it.id == "invite-accounts" } }
                steps.form.onSave()
                awaitSteps { it.form.row("invite-expiry").error != null }
                server.count(HttpMethod.Post, INVITES) shouldBe 0
                fill("invite-expiry", "86400")
                awaitSteps().form.onSave()
                awaitSteps { it.end != null }
            }
            val body = server.sent<CreateInviteBody>(HttpMethod.Post, INVITES).single()
            body shouldBe CreateInviteBody(setOf(Permission.Global), expiry = InviteExpiry.After(86_400))
        }

        test("invites tell who came through them, and past ones are apart") {
            val now = Clock.System.now()
            val kim = user("kim")
            val watch = setOf<Permission>(Permission.ViewCollection)
            val family = Invite(
                secret = SECRET,
                permissions = watch,
                createdByUserId = UserId("user"),
                expiresAt = now + 12.days + 1.hours,
                name = "Family",
                maxUses = 10,
                useCount = 3,
                users = listOf(InvitedUser(kim.user, now)),
            )
            val past = listOf(
                Invite("used", watch, UserId("user"), useCount = 1, users = listOf(InvitedUser(user("ana").user, now))),
                Invite("ended", watch, UserId("user"), maxUses = null, useCount = 2, endedAt = now),
                Invite("expired", watch, UserId("user"), expiresAt = now - 1.days),
            )
            val server = server(own, kim, invites = listOf(family) + past)
            server.bodies["$INVITES/used"] = { "" }
            showThings(server.presenter()) {
                val model = await { it.items != null }
                val item = model.items.shouldNotBeNull().last()
                item.title shouldBe "Family"
                item.text shouldBe "Watch · 3 of 10 used · Expires in 12 days"
                val fold = model.fold.shouldNotBeNull()
                fold.items.map { it.text } shouldBe
                    listOf("Watch · Used by Ana", "Watch · 2 used · Ended", "Watch · Expired")
                openId = item.id
                val page = awaitPage()
                page.rows shouldContain ThingRow.Info(null, "2 more accounts no longer exist.")
                page.topic("user-kim").onOpen()
                awaitPage { it.id == "kim" }.text.orEmpty() shouldContain "Joined with Family"
            }
            showThings(server.presenter()) {
                val fold = await { it.fold != null }.fold.shouldNotBeNull()
                fold.items
                    .first()
                    .actions
                    .run("forget-invite")
                awaitPage { it.question != null }.question?.text shouldBe "Accounts that were created with it stay."
                confirm()
                await { server.count(HttpMethod.Delete, "$INVITES/used") == 1 }
            }
        }

        test("a refusal after the form was closed is shown as an error") {
            val gate = CompletableDeferred<Unit>()
            val server = server(own, user("kim"))
            server.bodies["$KIM/limits"] = {
                gate.await()
                ""
            }
            server.statuses["$KIM/limits"] = HttpStatusCode.InternalServerError
            showThings(server.presenter(), openId = "kim", isOneForm = true) {
                val form = awaitForm()
                form.row("streams").onEdit(SettingInput.Amounts(SettingAmount("2")))
                awaitForm { it !== form }.onSave()
                awaitForm { it.isBusy }.onDismiss()
                await { it.open == null }
                gate.complete(Unit)
                val feedback = await { it.feedback != null }.feedback.shouldNotBeNull()
                feedback.text shouldBe "The limits weren't saved. Try again."
                feedback.isError shouldBe true
            }
        }

        test("the web form says that other permissions sign the user out") {
            showThings(server(own, user("kim")).presenter(), openId = "kim", isOneForm = true) {
                awaitForm()
                    .sections
                    .first()
                    .help
                    .orEmpty() shouldContain "signs them out everywhere"
            }
        }

        test("the permissions that are shown can also be used with the identity provider") {
            val server = server(own, user("kim", authSource = AuthSource.BOTH))
            server.bodies["$KIM/permissions"] = { "" }
            showThings(server.presenter(), openId = "kim", isOneForm = true) {
                awaitPage().actions.run("use-permissions")
                awaitPage { it.question != null }.question?.text.orEmpty() shouldContain "signs them out everywhere"
                confirm()
                await { server.count(HttpMethod.Put, "$KIM/permissions") == 1 }
            }
            server.sent<Set<Permission>>(HttpMethod.Put, "$KIM/permissions").single() shouldBe setOf(Permission.ViewCollection)
            showThings(server(own, user("kim")).presenter(), openId = "kim") {
                awaitPage().actions.map { it.id } shouldNotContain "use-permissions"
            }
        }
    })
