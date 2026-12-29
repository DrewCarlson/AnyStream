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
package anystream.ui.settings.pages

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import anystream.client.api.SettingsConnection
import anystream.presentation.app.MainMenuModel
import anystream.presentation.app.SettingsListScreenModel
import anystream.presentation.app.SignOutModel
import anystream.presentation.settings.pages.SettingEntry
import anystream.presentation.settings.pages.SettingPlace
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingKind
import anystream.routing.Routes
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainInOrder
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe

private val pages = settings(
    you = listOf(page("account", "Account"), page("playback", "Playback")),
    server = listOf(page("overview", "Overview"), page("downloads", "Downloads")),
)

private val results = listOf(
    SettingResult("Backups", "Every day", listOf("Backups"), SettingPlace("backups", "backups.automatic", "backups.interval")),
    SettingResult(
        title = "Movies",
        text = "/media/movies",
        path = listOf("Libraries"),
        place = null,
        entry = SettingEntry("movies", "Movies", thing = ThingKind.LIBRARY),
    ),
)

class SettingsListTest :
    FunSpec({
        fun list(
            settings: SettingsModel = pages,
            menu: MainMenuModel = MainMenuModel(),
            model: SettingsListScreenModel = SettingsListScreenModel(),
            waitingRequests: Int = 0,
            onOpen: (Routes) -> Unit = {},
        ) = phone { SettingsListScreen(settings, model, menu, FakeThings.kim, onOpen, waitingRequests = waitingRequests) }

        test("a page is opened from the list of a phone") {
            val opened = mutableListOf<Routes>()
            list(onOpen = { opened += it }).use { screen ->
                screen.names shouldContainInOrder listOf("Settings", "Kim", "You", "Account", "Playback", "Overview", "Sign out")
                screen.names shouldNotContain "Applies to everyone"
                screen.click("Playback")
            }
            opened shouldBe listOf(Routes.SettingsPage("playback"))
        }

        test("the server is only there for those who can see something of it") {
            list(settings(listOf(page("account", "Account")))).use { it.names shouldNotContain "Server" }

            var opened = 0
            val menu = MainMenuModel(onServerClicked = { opened++ }, attentionCount = 3)
            list(settings(listOf(page("account", "Account"))), menu, SettingsListScreenModel("3 streams, 1 transcoding")).use { screen ->
                screen.textsOf("Server") shouldContain "3 streams, 1 transcoding"
                screen.node("Server").config.getOrNull(SemanticsProperties.StateDescription) shouldBe "Needs attention: 3"
                screen.click("Server")
            }
            opened shouldBe 1
        }

        test("the row of the downloads counts the requests that wait") {
            val menu = MainMenuModel(onDownloadsClicked = {})
            val account = settings(listOf(page("account", "Account")))
            list(account, menu, waitingRequests = 2).use { screen ->
                screen.textsOf("Downloads") shouldContain "2"
                screen.node("Downloads").config.getOrNull(SemanticsProperties.StateDescription) shouldBe "Requests: 2"
            }
            list(account, menu).use {
                it
                    .node("Downloads")
                    .config
                    .getOrNull(SemanticsProperties.StateDescription)
                    .shouldBeNull()
            }
        }

        test("the page with the profiles counts who waits for an answer") {
            val model = settings(listOf(page("account", "Account"), page("profiles", "Profiles", requests = 2)))
            val lists = listOf(
                list(model),
                television { SettingsList(model, activePage = "account", onPage = {}, onLeave = {}) },
            )
            lists.forEach { shown ->
                shown.use { screen ->
                    screen.textsOf("Profiles") shouldContain "2"
                    screen.node("Profiles").config.getOrNull(SemanticsProperties.StateDescription) shouldBe "Requests: 2"
                }
            }
        }

        test("signing out asks and tells what is removed") {
            var signedOut = 0
            val signOut = SignOutModel("The 4 titles saved on this device are removed.") { signedOut++ }
            list(menu = MainMenuModel(signOut = signOut)).use { screen ->
                screen.click("Sign out")
                signedOut shouldBe 0
                screen.names shouldContainInOrder listOf("Sign out?", "The 4 titles saved on this device are removed.")
                screen.click("Cancel")
                signedOut shouldBe 0
                screen.names shouldNotContain "Sign out?"
            }
        }

        test("results take the place of the list and lead to the setting or the thing") {
            val opened = mutableListOf<Routes>()
            list(settings(query = "b", results = results), onOpen = { opened += it }).use { screen ->
                screen.names shouldNotContain "Sign out"
                screen.textsOf("Backups") shouldContain "Every day · Backups"
                screen.click("Backups")
                screen.click("Movies")
            }
            val page = opened.first() as Routes.SettingsPage
            page.page shouldBe "backups"
            page.place.id shouldBe "backups.interval"
            opened.last() shouldBe Routes.SettingsThing("libraries", ThingKind.LIBRARY, "movies")
        }

        test("a search without results says so") {
            list(settings(query = "xyz", results = emptyList())).use { it.names shouldContain "Nothing found" }
        }

        test("the reason why the server can't be reached is above the pages") {
            val offline = settings(
                you = listOf(page("account", "Account")),
                connection = SettingsConnection.OFFLINE,
                problem = "Can't reach the server.",
            )
            list(offline).use { it.names shouldContainInOrder listOf("Can't reach the server.", "Try again", "Account") }
        }

        test("beside the page a remote control shows each page that it passes") {
            val shown = mutableListOf<String>()
            television { SettingsList(pages, activePage = "account", onPage = { shown += it }, onLeave = {}) }.use { screen ->
                screen.moveTo("Account", Key.DirectionDown)
                shown.clear()
                screen.press(Key.DirectionDown, times = 2)
                screen.focused shouldBe "Overview"
            }
            shown shouldBe listOf("playback", "overview")
        }

        test("the open page is marked beside it") {
            tablet { SettingsList(pages, activePage = "playback", onPage = {}, onLeave = {}) }.use { screen ->
                screen.node("Playback").config.getOrNull(SemanticsProperties.Selected) shouldBe true
                screen.node("Account").config.getOrNull(SemanticsProperties.Selected) shouldBe false
            }
        }
    })
