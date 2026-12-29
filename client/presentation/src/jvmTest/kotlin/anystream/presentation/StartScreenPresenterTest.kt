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

import anystream.client.StartGate
import anystream.client.json
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Profile
import anystream.models.api.SwitchProfileResponse
import anystream.presentation.app.AppModel
import anystream.presentation.app.AppProps
import anystream.presentation.auth.login.LoginScreenModel
import anystream.presentation.media.MediaScreenModel
import anystream.presentation.profile.ProfilesScreenModel
import anystream.routing.AppShortcut
import anystream.routing.DeepLinks
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.flow.StateFlow

private const val PROFILES = "/api/household/profiles"
private const val SWITCH = "/api/household/switch"
private const val SAVED = """{"userId":"user","tab":"home"}"""

class StartScreenPresenterTest :
    FunSpec({
        val owner = Profile(UserPublic(UserId("user"), "user", "User"), hasPin = true, pinVersion = "1")
        val open = Profile(owner.user, hasPin = false)
        val child = Profile(UserPublic(UserId("child"), "child", "Child", isManaged = true), hasPin = false)

        suspend fun server(vararg profiles: Profile): FakeServer {
            val server = FakeServer()
            server.bodies[PROFILES] = { json.encodeToString(profiles.toList()) }
            server.bodies["/api/media/movie"] = { details("movie") }
            val client = server.client()
            server.session.writePermissions(setOf(Permission.Global))
            client.household.getProfiles()
            server.requests.clear()
            return server
        }

        fun FakeServer.answerSwitch(profile: Profile) {
            bodies[SWITCH] = {
                json.encodeToString(SwitchProfileResponse("${profile.user.id}-token", profile.user, setOf(Permission.ViewCollection)))
            }
        }

        fun FakeServer.start(
            deepLinks: DeepLinks = DeepLinks(),
            block: suspend (StateFlow<Any>) -> Unit,
        ) {
            val client = restartedClient()
            val presenter = appPresenter(this, client, deepLinks)
            present({ presenter.model(AppProps(savedScreens = SAVED)) }, block)
        }

        suspend fun StateFlow<Any>.awaitStart(predicate: (ProfilesScreenModel.Loaded) -> Boolean = { true }) =
            awaitModel<AppModel> { model -> (model.appUiModel.screen as? ProfilesScreenModel.Loaded)?.let(predicate) == true }
                .appUiModel.screen as ProfilesScreenModel.Loaded

        test("only the PIN is asked until it was entered, and then the link opens") {
            val server = server(owner)
            server.answerSwitch(owner)
            val deepLinks = DeepLinks()
            deepLinks.open("anystream://open/media/movie")
            server.start(deepLinks) { models ->
                val model = models.awaitStart { it.pinPrompt != null }
                val app = (models.value as AppModel).appUiModel
                app.isAtStart shouldBe true
                app.showTabs shouldBe false
                app.canGoBack shouldBe false
                app.saveScreens() shouldBe SAVED
                model.signOut.shouldNotBeNull()
                model.onManage.shouldBeNull()
                // The client loads the names of the libraries by itself.
                server.requests.map { it.url.encodedPath }.toSet() - "/api/library" shouldBe setOf(PROFILES)

                server.statuses[SWITCH] = HttpStatusCode.Forbidden
                model.pinPrompt.shouldNotBeNull().onConfirm("0000")
                val refused = models.awaitStart { it.pinPrompt?.error == "Incorrect PIN." && !it.isSwitching }
                deepLinks.pending.value.shouldNotBeNull()
                server.statuses.clear()
                refused.pinPrompt.shouldNotBeNull().onConfirm("1234")
                val next = models.awaitModel<AppModel> { it.appUiModel.screen is MediaScreenModel.Loaded }.appUiModel
                next.isAtStart shouldBe false
                deepLinks.pending.value.shouldBeNull()
            }
        }

        test("the last profile without a PIN is entered without another session") {
            val server = server(open, child)
            server.start { models ->
                val model = models.awaitStart()
                model.pinPrompt.shouldBeNull()
                model.currentUserId shouldBe open.user.id
                model.onSelect(open)
                models.awaitModel<AppModel> { !it.appUiModel.isAtStart }
            }
            server.requests.map { it.url.encodedPath }.contains(SWITCH) shouldBe false
            server.session.fetchToken() shouldBe "test-token"
        }

        test("another profile gets the link when it can see the title, but no notification of somebody else") {
            listOf(true, false).forEach { canSee ->
                val server = server(owner, child)
                server.answerSwitch(child)
                if (!canSee) server.missing += "/api/media/movie"
                val deepLinks = DeepLinks()
                deepLinks.open("anystream://open/media/movie")
                deepLinks.open(AppShortcut.REQUESTS)
                server.start(deepLinks) { models ->
                    models.awaitStart().onSelect(child)
                    val isExpected = { model: AppModel ->
                        !model.appUiModel.isAtStart && (model.appUiModel.screen is MediaScreenModel.Loaded) == canSee
                    }
                    models.awaitModel<AppModel> { isExpected(it) && it.appUiModel.userId == child.user.id }
                    server.requests.map { it.url.encodedPath } shouldContain "/api/media/movie"
                    deepLinks.pending.value.shouldBeNull()
                    deepLinks.shortcut.value.shouldBeNull()
                }
            }
        }

        test("without the server a device that knows no PIN offers another try and to sign out") {
            val server = FakeServer()
            server.client()
            server.session.writePermissions(setOf(Permission.ViewCollection))
            server.start { models ->
                fun failed(model: AppModel) = model.appUiModel.screen as? ProfilesScreenModel.LoadingFailed
                val failed = failed(models.awaitModel<AppModel> { failed(it) != null }).shouldNotBeNull()
                failed.message shouldContain "Couldn't reach your server"
                server.session.fetchGate() shouldBe StartGate.UNKNOWN
                server.bodies[PROFILES] = { json.encodeToString(listOf(open)) }
                failed.onRetry()
                models.awaitModel<AppModel> { !it.appUiModel.isAtStart }
            }
        }

        test("signing out is possible without the PIN") {
            server(owner).start { models ->
                models
                    .awaitStart()
                    .signOut
                    .shouldNotBeNull()
                    .onSignOut()
                models.awaitModel<AppModel> { it.appUiModel.screen is LoginScreenModel }
            }
        }

        test("a PIN that was set on another device meanwhile isn't replaced") {
            val server = server(open, child)
            server.start { models ->
                models.awaitStart().onSelect(child)
                val question = models.awaitStart { it.ownPin != null }.ownPin.shouldNotBeNull()
                server.bodies[PROFILES] = { json.encodeToString(listOf(owner, child)) }
                question.onConfirm("9999")
                val model = models.awaitStart { it.message != null && !it.isSwitching }
                model.message shouldBe "User already has a PIN."
                model.ownPin.shouldBeNull()
                model.profiles.first().hasPin shouldBe true
            }
            server.requests.none { it.url.encodedPath.endsWith("/pin") } shouldBe true
        }
    })
