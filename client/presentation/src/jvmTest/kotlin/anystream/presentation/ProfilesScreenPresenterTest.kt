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
package anystream.presentation

import anystream.client.json
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.CurrentlyWatching
import anystream.models.api.HomeResponse
import anystream.models.api.Popular
import anystream.models.api.Profile
import anystream.models.api.RecentlyAdded
import anystream.models.api.SwitchProfileResponse
import anystream.presentation.app.AppModel
import anystream.presentation.app.AppPresenter
import anystream.presentation.app.AppProps
import anystream.presentation.app.AuthState
import anystream.presentation.home.HomeScreenModel
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.profile.ProfilesScreenPresenter
import anystream.presentation.profile.ProfilesScreenProps
import anystream.routing.DeepLinks
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.content.TextContent
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CompletableDeferred

private val VIEWER = setOf(Permission.ViewCollection)

class ProfilesScreenPresenterTest :
    FunSpec({
        val owner = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = true)
        val child = Profile(UserPublic(UserId("child"), "child", "Child", isManaged = true), hasPin = false)
        val locked = Profile(UserPublic(UserId("locked"), "locked", "Locked", isManaged = true), hasPin = true)

        fun server() =
            FakeServer().apply {
                bodies["/api/household/profiles"] = { json.encodeToString(listOf(owner, child, locked)) }
                bodies["/api/household/switch"] = { json.encodeToString(SwitchProfileResponse("child-token", child.user, VIEWER)) }
            }

        fun FakeServer.switches() = requests.filter { it.url.encodedPath.endsWith("/switch") }.map { (it.body as TextContent).text }

        test("another person starts at their own home") {
            val server = server()
            // What it shows depends on who asks.
            server.bodies["/api/home"] = {
                val token = server.requests.last { it.url.encodedPath == "/api/home" }.headers["as-user-session"]
                homeOf(token.orEmpty())
            }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.Global))
            val deepLinks = DeepLinks()
            val presenter = appPresenter(server, client, deepLinks)
            val logins = mutableSetOf<Pair<UserId, Set<Permission>>>()
            present({
                presenter.model(AppProps()).also { model ->
                    (model.authState as? AuthState.Authed)?.let { logins += it.user.id to it.permissions }
                }
            }) { models ->
                fun AppModel.shows() = (appUiModel.screen as? HomeScreenModel.Loaded)?.recentlyAdded?.tvShows?.map { it.id.value }
                val home = models.awaitModel<AppModel> { it.shows() == listOf("test-token") }.appUiModel
                home.navigate(Routes.Details(MetadataId("title")))
                home.menu.onSwitchProfileClicked()
                val profiles = models
                    .awaitModel<AppModel> { it.appUiModel.screen is ProfilesScreenModel.Loaded }
                    .appUiModel.screen as ProfilesScreenModel.Loaded
                // The user is still asked about it.
                deepLinks.open("anystream://open/media/title?server=http%3A%2F%2Fother.example")

                profiles.onSelect(child)

                val next = models.awaitModel<AppModel> { it.shows() == listOf("child-token") }.appUiModel
                next.screenKeys shouldContainExactly listOf("home/home")
                next.userId shouldBe child.user.id
                next.linkPrompt.shouldBeNull()
                deepLinks.pending.value.shouldBeNull()
            }
            logins shouldBe setOf(owner.user.id to setOf(Permission.Global), child.user.id to VIEWER)
        }

        test("a wrong PIN can be corrected") {
            val server = server()
            server.statuses["/api/household/switch"] = HttpStatusCode.Forbidden
            val presenter = ProfilesScreenPresenter(server.client())
            var switches = 0
            present({ presenter.model(ProfilesScreenProps(onSwitched = { switches += 1 })) }) { models ->
                suspend fun awaitPrompt(predicate: (PinPrompt) -> Boolean) =
                    models
                        .awaitModel<ProfilesScreenModel.Loaded> { !it.isSwitching && it.pinPrompt?.let(predicate) == true }
                        .pinPrompt
                        .shouldNotBeNull()
                models.awaitModel<ProfilesScreenModel.Loaded>().onSelect(locked)
                awaitPrompt { it.error == null }.onConfirm("0000")
                val prompt = awaitPrompt { it.error != null }
                prompt.error shouldBe "Incorrect PIN."
                server.statuses["/api/household/switch"] = HttpStatusCode.TooManyRequests
                prompt.onConfirm("1111")
                awaitPrompt { it.error.orEmpty().startsWith("Too many incorrect PINs.") }.onDismiss()
                models.awaitModel<ProfilesScreenModel.Loaded> { it.pinPrompt == null }.onSelect(locked)
                server.statuses.remove("/api/household/switch")
                awaitPrompt { it.error == null }.onConfirm("1234")
                models.awaitModel<ProfilesScreenModel.Loaded> { it.pinPrompt == null }
            }
            switches shouldBe 1
            server.switches() shouldBe listOf("0000", "1111", "1234").map { """{"userId":"locked","pin":"$it"}""" }
        }

        test("a refused or failed switch is explained and stays") {
            val server = server()
            val presenter = ProfilesScreenPresenter(server.client())
            present({ presenter.model(ProfilesScreenProps(onSwitched = { error("not switched") })) }) { models ->
                mapOf(
                    HttpStatusCode.Conflict to "has no PIN",
                    HttpStatusCode.NotFound to "is no longer available",
                    HttpStatusCode.InternalServerError to "Couldn't switch to Child.",
                ).forEach { (status, message) ->
                    server.statuses["/api/household/switch"] = status
                    models.awaitModel<ProfilesScreenModel.Loaded> { !it.isSwitching && it.message == null }.onSelect(child)
                    val failed = models.awaitModel<ProfilesScreenModel.Loaded> { it.message != null }
                    failed.message.shouldNotBeNull() shouldContain message
                    failed.onMessageShown()
                }
                // It was set on another device.
                server.statuses["/api/household/switch"] = HttpStatusCode.Forbidden
                models.awaitModel<ProfilesScreenModel.Loaded> { !it.isSwitching && it.message == null }.onSelect(child)
                models
                    .awaitModel<ProfilesScreenModel.Loaded> { it.pinPrompt?.profile == child }
                    .pinPrompt
                    ?.error
                    .shouldBeNull()
            }
        }

        test("users set their own PIN before the first switch") {
            val server = server()
            val open = Profile(owner.user, hasPin = false)
            server.bodies["/api/household/profiles"] = { json.encodeToString(listOf(open, child, locked)) }
            server.bodies["/api/household/profiles/user/pin"] = { "" }
            val presenter = ProfilesScreenPresenter(server.client())
            var switches = 0
            present({ presenter.model(ProfilesScreenProps(onSwitched = { switches += 1 })) }) { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onSelect(child)
                server.statuses["/api/household/profiles/user/pin"] = HttpStatusCode.InternalServerError
                models
                    .awaitModel<ProfilesScreenModel.Loaded> { it.ownPin != null }
                    .ownPin
                    .shouldNotBeNull()
                    .onConfirm("1234")
                val failed = models.awaitModel<ProfilesScreenModel.Loaded> { it.ownPin?.error != null && !it.isSwitching }
                server.switches().size shouldBe 0
                server.statuses.clear()
                failed.ownPin.shouldNotBeNull().onConfirm("1234")
                models.awaitModel<ProfilesScreenModel.Loaded> { it.ownPin == null && !it.isSwitching && switches == 1 }
            }
            server.switches().size shouldBe 1
        }

        test("who can only watch switches without a PIN of their own") {
            val server = server()
            val open = Profile(owner.user, hasPin = false, needsPin = false)
            server.bodies["/api/household/profiles"] = { json.encodeToString(listOf(open, child, locked)) }
            val presenter = ProfilesScreenPresenter(server.client())
            var switches = 0
            present({ presenter.model(ProfilesScreenProps(onSwitched = { switches += 1 })) }) { models ->
                models.awaitModel<ProfilesScreenModel.Loaded>().onSelect(child)
                models.awaitModel<ProfilesScreenModel.Loaded> { !it.isSwitching && switches == 1 }.ownPin.shouldBeNull()
            }
        }

        test("a second press doesn't switch twice, and the current profile leads home") {
            val server = server()
            val answer = CompletableDeferred<Unit>()
            server.bodies["/api/household/switch"] = {
                answer.await()
                json.encodeToString(SwitchProfileResponse("child-token", child.user, VIEWER))
            }
            val presenter = ProfilesScreenPresenter(server.client())
            var switches = 0
            present({ presenter.model(ProfilesScreenProps(onSwitched = { switches += 1 })) }) { models ->
                val loaded = models.awaitModel<ProfilesScreenModel.Loaded>()
                loaded.onManage.shouldNotBeNull()
                loaded.onSelect(owner)
                switches shouldBe 1
                loaded.onSelect(child)
                loaded.onSelect(child)
                models.awaitModel<ProfilesScreenModel.Loaded> { it.isSwitching }.onSelect(owner)
                answer.complete(Unit)
                models.awaitModel<ProfilesScreenModel.Loaded> { !it.isSwitching }
            }
            switches shouldBe 2
            server.switches().size shouldBe 1
        }

        test("a server without profiles says so, and a failure can be retried") {
            val server = server()
            server.missing += "/api/household/profiles"
            val presenter = ProfilesScreenPresenter(server.client())
            present({ presenter.model(ProfilesScreenProps(onSwitched = {})) }) { models ->
                val old = models.awaitModel<ProfilesScreenModel.LoadingFailed>()
                old.message shouldContain "Update your server"
                server.missing.clear()
                old.onRetry()
                models.awaitModel<ProfilesScreenModel.Loaded>().profiles.map { it.user.id } shouldBe
                    listOf(owner, child, locked).map { it.user.id }
            }
        }
    })

private fun homeOf(showId: String): String =
    json.encodeToString(
        HomeResponse(
            currentlyWatching = CurrentlyWatching(emptyList(), emptyMap(), emptyMap(), emptyList()),
            recentlyAdded = RecentlyAdded(emptyMap(), listOf(show(showId))),
            popular = Popular(emptyMap(), emptyList()),
        ),
    )
