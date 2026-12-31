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
package anystream.ui.sites

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import anystream.presentation.app.SettingsPageScreenModel
import anystream.presentation.core.LastLoaded
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.FakeSitesPresenter
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.SiteSearchModel
import anystream.presentation.settings.things.StepsModel
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingQuestion
import anystream.presentation.settings.things.ThingsModel
import anystream.presentation.settings.things.ThingsProps
import anystream.routing.Routes
import anystream.ui.ScreenFixture
import anystream.ui.forms.Device
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.ThingScreen
import anystream.ui.forms.show
import anystream.ui.settings.pages.SettingsPageScreen
import anystream.ui.settings.pages.SettingsSlots
import anystream.ui.settings.pages.page
import anystream.ui.settings.pages.screenGroup
import anystream.ui.settings.pages.settings
import anystream.ui.settings.pages.textsOf
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.ints.shouldBeLessThan
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

@Composable
private fun SitesPage(
    things: ThingsModel,
    onOpen: (Routes) -> Unit = {},
) {
    val page = page("downloads", "Downloads", screenGroup("downloads.sites", "Sites"))
    SettingsPageScreen(
        model = SettingsPageScreenModel(page.id, mapOf(ThingKind.SEARCH_SITE to things)),
        settings = settings(listOf(page)),
        onOpen = onOpen,
        onBackClick = {},
        slots = SettingsSlots(),
    )
}

/** The list and the page of a site, as the app opens them. */
@Composable
private fun Sites(start: ThingsModel = FakeSites.emptyList) {
    var openId by remember { mutableStateOf<String?>(null) }
    val presenter = remember { FakeSitesPresenter(start) }
    val model = presenter.model(
        ThingsProps(
            isOneForm = false,
            openId = openId,
            onOpen = { openId = it },
            onClose = { openId = null },
            lastLoaded = LastLoaded(),
        ),
    )
    if (model.open == null) {
        SitesPage(model, onOpen = { openId = (it as Routes.SettingsThing).id })
    } else {
        ThingScreen(model, onBackClick = { openId = null })
    }
}

private fun manySites(count: Int = 50) =
    List(count) { FakeSites.item("site-$it", "Site $it", "Torrents · Movies, shows", "English", needsAccount = it % 3 == 0) }

class SiteScreensTest :
    FunSpec({
        val events = mutableListOf<String>()

        fun Device.search(search: SiteSearchModel) = show { AddSiteScreen(FakeSites.model(search, onClose = { events += "close" })) }

        fun Device.form(form: StepsModel) = show { AddSiteScreen(FakeSites.model(form = form, onClose = { events += "close all" })) }

        beforeTest { events.clear() }

        Device.entries.forEach { device ->
            val name = device.name.lowercase()

            test("a site is found, added and removed on a $name") {
                device.show { Sites() }.use { screen ->
                    screen.names shouldContainAll listOf("No sites yet", FakeSites.emptyList.emptyText, "Add a site")
                    screen.click("Add a site")
                    screen.names shouldContainAll listOf("Search sites", "Amber Bay", "Nordzb", "High Wall")
                    if (device == Device.TELEVISION) screen.press(Key.DirectionCenter)
                    screen.enterText("twin")
                    screen.names shouldNotContain "Amber Bay"
                    screen.click("Twin Harbor")
                    screen.names shouldContain "Add Twin Harbor"
                    screen.click("Add site")
                    screen.names shouldContainAll listOf("Twin Harbor was added", "Twin Harbor", "Add a site")
                    screen.names shouldNotContain "No sites yet"
                    screen.click("Twin Harbor")
                    screen.click("Remove site")
                    screen.names shouldContain "Remove Twin Harbor?"
                    screen.click("Remove")
                    screen.names shouldContain "No sites yet"
                }
            }

            test("adding a site is above those that are there on a $name") {
                device.show { SitesPage(FakeSites.list) }.use { screen ->
                    screen.boundsOf("Add a site").bottom shouldBeLessThan screen.boundsOf("Amber Bay").bottom
                    screen.names shouldContain "Nordzb of Kim"
                    screen.textsOf("Needs attention") shouldContain "Twin Harbor"
                }
            }

            test("the search has the focus at once and tells what is there on a $name") {
                device.search(FakeSites.search()).use { screen ->
                    screen.focused shouldBe "Search sites"
                    screen.textsOf("Amber Bay") shouldContainAll listOf("Added", "English · No account")
                    screen.textsOf("Nordzb") shouldContainAll listOf("2 accounts added", "English, German · Account needed")
                    screen.textsOf("High Wall") shouldContain "The site only lets browsers in."
                    screen.node("High Wall").config.contains(SemanticsActions.OnClick) shouldBe false
                }
            }

            test("only the sites in sight are drawn on a $name") {
                device.search(FakeSites.search(manySites(), moreText = "50 of 640 sites. Search to find more.")).use { screen ->
                    screen.names.count { it.startsWith("Site ") } shouldBeLessThan 20
                }
            }

            test("screen readers hear what each change has found on a $name") {
                var search by mutableStateOf(FakeSites.search())
                device.show { AddSiteScreen(FakeSites.model(search)) }.use { screen ->
                    screen.node("5 sites").config.contains(SemanticsProperties.LiveRegion) shouldBe true
                    search = FakeSites.nothing
                    screen.advance(1.seconds)
                    screen.names shouldNotContain "5 sites"
                    screen.node("No sites found").config.contains(SemanticsProperties.LiveRegion) shouldBe true
                }
            }

            test("a removal says why it takes long on a $name") {
                val question = ThingQuestion(
                    title = "Remove Amber Bay?",
                    text = "Its settings are deleted.",
                    confirm = "Remove",
                    isBusy = true,
                    busyText = "This can take long.",
                    onConfirm = {},
                    onDismiss = {},
                )
                device.show { QuestionDialog(question) }.use { it.names shouldContain "This can take long." }
            }

            test("filters are chosen on a $name") {
                val filters = FakeSites.filters { id, value -> events += "$id=$value" }
                val search = FakeSites.search(filters = filters, onWithoutAccount = { events += "without=$it" })
                device.search(search).use { screen ->
                    val content = screen.names.first { it.startsWith("Content") }
                    screen.click(content)
                    screen.click("Anime")
                    screen.click("No account needed")
                }
                events shouldBe listOf("content=ANIME", "without=true")
            }

            test("the search tells when there is nothing to choose from on a $name") {
                device.search(FakeSites.loading).use { screen ->
                    screen.names shouldNotContain "No account needed"
                    screen.focused shouldBe "Search sites"
                }
                device.search(FakeSites.search(sites = null, failure = "Failed", onRetry = { events += "retry" })).use { screen ->
                    screen.names shouldContain "Failed"
                    screen.click("Try again")
                }
                device.search(FakeSites.search(sites = null, failure = "Update your server to add sites.")).use { screen ->
                    screen.names shouldNotContain "Try again"
                }
                device.search(FakeSites.nothing).use { it.names shouldContain "Show 1 other site" }
                events shouldBe listOf("retry")
            }

            test("a site can be added although its test has failed on a $name") {
                val form = FakeSites.form(problem = FakeSites.refusedForm.problem, onSkip = { events += "skip" })
                device.form(form).use { screen ->
                    screen.names shouldContain "The site refused the username or password."
                    screen.click("Add anyway")
                }
                events shouldBe listOf("skip")
            }

            test("Back leads from the form to the search, but not without a question on a $name") {
                device.form(FakeSites.form(onBack = { events += "back" })).use { screen ->
                    screen.goBack()
                    screen.names shouldContain "Discard what you entered?"
                    screen.click("Keep editing")
                    events.shouldBeEmpty()
                    screen.goBack()
                    screen.click("Discard")
                }
                events shouldBe listOf("back")
                events.clear()
                val empty = SettingFormModel(
                    id = "site",
                    title = "Add Twin Harbor",
                    help = null,
                    rows = FakeSites.rows,
                    isBusy = false,
                    hasChanges = false,
                    error = null,
                    testResult = null,
                    onSave = {},
                    onTest = null,
                    onDismiss = {},
                )
                device.form(FakeSites.form(onBack = { events += "back" }).copy(form = empty)).use { it.goBack() }
                events shouldBe listOf("back")
            }

            test("an address without https is a warning on a $name") {
                device.form(FakeSites.form().let { it.copy(form = FakeThings.form(it.title, FakeSites.rows.takeLast(3))) }).use { screen ->
                    screen.names shouldContain "Not encrypted"
                }
            }
        }

        test("a remote control adds the first site and starts at it afterwards") {
            Device.TELEVISION.show { Sites() }.use { screen ->
                screen.focused shouldBe "Add a site"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Search sites"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Amber Bay"
                screen.moveTo("Twin Harbor", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Add Twin Harbor"
                screen.goBack()
                screen.focused shouldBe "Keep editing"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Twin Harbor"
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Add site"
                screen.press(Key.DirectionCenter)
                screen.names shouldNotContain "Search sites"
                screen.focused shouldBe "Twin Harbor"
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Add a site"
            }
        }

        test("a remote control removes a site, and the focus stays in the list") {
            Device.TELEVISION.show { Sites(FakeSites.list) }.use { screen ->
                screen.moveTo("Nordzb", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Remove site"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Cancel"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Nordzb was removed"
                screen.names shouldNotContain "Nordzb"
                (screen.focused in screen.names) shouldBe true
            }
        }

        test("a remote control gets to the filters from the sites and back") {
            val filters = FakeSites.filters { id, value -> events += "$id=$value" }
            Device.TELEVISION.search(FakeSites.search(manySites(), filters = filters)).use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Type"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Torrents and Usenet"
                screen.moveTo("Usenet", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                events shouldBe listOf("protocol=USENET")
                screen.focused shouldBe "Type"
                screen.press(Key.DirectionRight)
                screen.focused?.startsWith("Site ") shouldBe true
                screen.press(Key.DirectionLeft)
                screen.names shouldContain screen.focused
                screen.focused?.startsWith("Site ") shouldBe false
            }
        }

        test("a remote control reads all sites and what is below them") {
            val more = "50 of 640 sites. Search to find more."
            Device.TELEVISION.search(FakeSites.search(manySites(), moreText = more)).use { screen ->
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionDown, times = 55)
                screen.focused shouldBe "Site 49"
                screen.boundsOf(more).bottom shouldBeLessThan 540f
            }
        }

        test("a remote control isn't lost when a button is gone") {
            var search by mutableStateOf(FakeSites.nothing)
            Device.TELEVISION.show { AddSiteScreen(FakeSites.model(search)) }.use { screen ->
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Show 1 other site"
                search = FakeSites.search()
                screen.advance(1.seconds)
                screen.focused shouldBe "Search sites"
            }
        }

        test("a remote control reaches all fields, the test and the main button") {
            val form = FakeSites.form(onAdd = { events += "add" })
            Device.TELEVISION.form(form).use { screen ->
                screen.focused shouldBe "Pages of the site"
                val passed = List(30) {
                    screen.press(Key.DirectionDown)
                    screen.focused
                }
                passed shouldContainAll listOf("Username", "Password", "API key", "Cookies", "Two-factor code", "Name", "Add site")
                screen.press(Key.DirectionCenter)
            }
            events shouldBe listOf("add")
        }

        test("another text starts at the top again") {
            var search by mutableStateOf(FakeSites.search(manySites()))
            Device.TELEVISION.show { AddSiteScreen(FakeSites.model(search)) }.use { screen ->
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionDown, times = 20)
                screen.names shouldNotContain "Site 0"
                search = FakeSites.search(manySites(), text = "s")
                screen.advance(1.seconds)
                screen.names shouldContain "Site 0"
            }
        }

        test("closing the search closes everything") {
            Device.entries.forEach { device -> device.search(FakeSites.search()).use { it.goBack() } }
            Device.PHONE.search(FakeSites.search()).use { it.click("Close") }
            events shouldBe List(4) { "close" }
        }

        test("an older server has no button in its empty list") {
            Device.TELEVISION.show { SitesPage(FakeSites.emptyList.copy(add = null)) }.use { screen ->
                screen.names shouldContain "No sites yet"
                screen.names shouldNotContain "Add a site"
            }
        }

        test("a phone that lies has the filters beside the sites") {
            ScreenFixture(
                width = 860,
                height = 400,
                isTelevision = false,
                hasTabs = false,
                screens = mapOf("screen" to { AddSiteScreen(FakeSites.model()) }),
            ).use { screen ->
                screen.boundsOf("Search sites").right shouldBeLessThan screen.boundsOf("Amber Bay").left
                screen.names shouldContain "Content"
            }
        }
    })
