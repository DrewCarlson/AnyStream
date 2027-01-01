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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeServer
import anystream.PathRouter
import anystream.all
import anystream.client.api.SettingsConnection
import anystream.components.LocalMobileNavigation
import anystream.components.MobileNavigationState
import anystream.presentation.policies.PolicyEditorPresenter
import anystream.presentation.policies.PolicyListPresenter
import anystream.presentation.policies.PolicyPresenters
import anystream.presentation.policies.PolicySetupPresenter
import anystream.presentation.policies.SeasonGroupPresenter
import anystream.presentation.policies.TitlePolicyPresenter
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingEntry
import anystream.presentation.settings.pages.SettingGroupContent
import anystream.presentation.settings.pages.SettingGroupModel
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingPlace
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.presentation.settings.things.FakeSitesPresenter
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingKind
import anystream.presentation.settings.things.ThingsModel
import anystream.presentation.settings.things.ThingsPresenter
import anystream.presentation.settings.things.ThingsProps
import anystream.settle
import anystream.waitUntil
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = PathRouter("/settings")
    private val navigation = MobileNavigationState().apply { mobile = false }
    private var composition: Composition? = null
    private var query by mutableStateOf("")
    private var isLoadingPages by mutableStateOf(false)
    private var results by mutableStateOf<List<SettingResult>?>(null)
    private var hasServer by mutableStateOf(true)
    private var hasDownloads by mutableStateOf(false)

    private val webhooks = object : ThingsPresenter {
        @Composable
        override fun model(props: ThingsProps): ThingsModel =
            FakeThings.list.copy(open = FakeThings.page.takeIf { props.openId == "lights" }, banner = null, feedback = null)
    }

    private val policies = PolicyPresenters(
        list = PolicyListPresenter(server.client),
        editor = PolicyEditorPresenter(server.client),
        setup = PolicySetupPresenter(server.client),
        title = TitlePolicyPresenter(server.client),
        seasonGroup = SeasonGroupPresenter(server.client),
    )

    @BeforeTest
    fun prepare() = LastPlace.clear()

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        localStorage.clear()
    }

    private fun page(
        id: String,
        title: String,
        content: SettingGroupContent = SettingGroupContent.Rows(
            listOf(FakeThings.row("$id.on", "On", SettingControl.Switch(isOn = true), "On")),
        ),
    ) = SettingPageModel(
        id = id,
        title = title,
        help = null,
        icon = id,
        groups = listOf(SettingGroupModel("$id.group", null, help = null, scope = null, content = content)),
        advanced = emptyList(),
    )

    private fun model(): SettingsModel {
        val downloads = page("downloads", "Downloads", SettingGroupContent.Screen(ThingKind.SEARCH_SITE.screen))
        val own = SettingSectionModel("own", "You", listOf(page("account", "Account"), page("playback", "Playback")))
        val shared = SettingSectionModel(
            id = "server",
            title = "Server",
            pages = listOfNotNull(
                page("network", "Network"),
                page("integrations", "Integrations", SettingGroupContent.Screen("webhooks")),
                downloads.takeIf { hasDownloads },
            ),
        )
        return SettingsModel(
            sections = listOfNotNull(own, shared.takeIf { hasServer }),
            connection = SettingsConnection.READY,
            problem = null,
            search = SettingSearchModel(query, { query = it }, isChangedOnly = false, onChangedOnly = {}, results = results),
            isAdvancedShown = false,
            onShowAdvanced = {},
            form = null,
            feedback = null,
            onRetry = {},
            isLoadingPages = isLoadingPages,
        )
    }

    private fun show(
        router: Router = this.router,
        content: @Composable (SettingsModel) -> Unit,
    ) {
        composition = renderComposable(root) {
            val model = model()
            FakeApp(server.client, router) {
                CompositionLocalProvider(LocalSettings provides model, LocalMobileNavigation provides navigation) { content(model) }
            }
        }
    }

    private fun showMenu(activePage: String? = "account") = show { SettingsMenu(it, activePage, onLeave = {}) }

    private fun showScreen(address: String) {
        router.navigate(address)
        router.opened.clear()
        show { SettingsScreen(mapOf(ThingKind.WEBHOOK to webhooks), policies) }
    }

    private val entries get() = root.all("nav[aria-label='Settings'] a")
    private val headings get() = root.all("h1").map { it.textContent.orEmpty() }

    private fun press(key: String) =
        document.activeElement!!.dispatchEvent(
            KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true, cancelable = true)),
        )

    @Test
    fun theMenuHasAllPagesAndTheWayBack() =
        runTest {
            showMenu(activePage = "network")
            assertEquals(
                listOf("/settings/account", "/settings/playback", "/settings/network", "/settings/integrations"),
                entries.map { it.getAttribute("href") },
            )
            assertEquals(listOf("Network"), root.all("[aria-current=page]").map { it.textContent })
            assertEquals(listOf("You", "Server"), root.all("nav ul").map { it.getAttribute("aria-label") })
            val back = root.all(".as-settings-menu-back").single()
            assertEquals("Back to Home", back.textContent)
            assertEquals("/home", back.getAttribute("href"))
        }

    @Test
    fun signingOutWaitsForWhatIsNotSaved() =
        runTest {
            val form = "/settings/integrations/webhook/lights"
            router.navigate(form)
            val changes = UnsavedChanges()
            show(GuardedRouter(router, changes)) {
                CompositionLocalProvider(LocalUnsavedChanges provides changes) {
                    HoldUnsavedChanges(hasChanges = true, address = form) {}
                    SettingsMenu(it, "integrations", onLeave = {})
                    UnsavedChangesDialog(changes)
                }
            }

            suspend fun signOut() {
                root.all("nav button").single { it.textContent == "Sign out" }.click()
                waitUntil { root.all("dialog button").any { it.textContent == "Sign out" } }
                root.all("dialog button").single { it.textContent == "Sign out" }.click()
                waitUntil { root.all("dialog").singleOrNull()?.getAttribute("aria-label") == "Discard your changes?" }
            }
            signOut()
            root.all("dialog button").single { it.textContent == "Keep editing" }.click()
            settle()
            assertEquals(form, router.path)
            assertTrue(server.client.user.isAuthenticated())
            assertFalse("DELETE /api/users/session" in server.requests)

            signOut()
            root.all("dialog button").single { it.textContent == "Discard" }.click()
            waitUntil { "DELETE /api/users/session" in server.requests }
            assertContains(server.requests, "DELETE /api/users/session")
            assertEquals("/login", router.path)
            assertFalse(server.client.user.isAuthenticated())
        }

    @Test
    fun thePagesOfTheServerAreStillExpectedWhileTheyAreLoaded() =
        runTest {
            hasServer = false
            isLoadingPages = true
            showMenu()
            assertEquals(2, entries.size)
            assertEquals(1, root.all("nav [role=status][aria-label=Loading]").size)
            hasServer = true
            isLoadingPages = false
            waitUntil { entries.size == 4 }
            assertEquals(4, entries.size)
            assertTrue(root.all("nav [aria-label=Loading]").isEmpty())
        }

    @Test
    fun theSearchLeadsToSettingsAndThings() =
        runTest {
            showMenu()
            val search = root.all("input[type=search]").single() as HTMLInputElement
            search.value = "li"
            search.dispatchEvent(Event("input", js("({ bubbles: true })")))
            waitUntil { query == "li" }
            assertEquals("li", query)

            results = listOf(
                SettingResult("Limit", "20 Mbps", listOf("Network"), SettingPlace("network", "network.group", "streaming.remote_max_mbps")),
                SettingResult("Lights", null, listOf("Integrations"), null, SettingEntry("lights", "Lights", thing = ThingKind.WEBHOOK)),
            )
            waitUntil { entries.size == 2 }
            assertEquals(
                listOf("/settings/network#streaming.remote_max_mbps", "/settings/integrations/webhook/lights"),
                entries.map { it.getAttribute("href") },
            )
            assertContains(entries.first().textContent.orEmpty(), "20 Mbps · Network")

            results = emptyList()
            waitUntil { entries.isEmpty() }
            assertEquals("Nothing found", root.all(".as-settings-menu-empty").single().textContent)
        }

    @Test
    fun arrowsMoveBetweenTheSearchAndTheEntries() =
        runTest {
            showMenu()
            settle()
            val search = root.all("input[type=search]").single()
            search.focus()
            press("ArrowDown")
            assertEquals("Account", document.activeElement?.textContent)
            press("ArrowDown")
            assertEquals("Playback", document.activeElement?.textContent)
            press("ArrowUp")
            press("ArrowUp")
            assertEquals<Any?>(search, document.activeElement)
        }

    @Test
    fun narrowWindowsHaveTheListAsAPage() =
        runTest {
            navigation.mobile = true
            showScreen("/settings")
            assertEquals(listOf("Settings"), headings)
            assertTrue(router.opened.isEmpty())
            entries.single { it.textContent == "Playback" }.click()
            waitUntil { headings == listOf("Playback") }
            assertEquals(listOf("Playback"), headings)
            val back = root.all(".as-back-link").single()
            assertEquals("Settings", back.textContent)
            back.click()
            waitUntil { headings == listOf("Settings") }
            assertEquals(listOf("Settings"), headings)
        }

    @Test
    fun wideWindowsOpenTheLastPage() =
        runTest {
            LastPlace.page = "network"
            showScreen("/settings")
            waitUntil { headings == listOf("Network") }
            assertEquals(listOf("/settings/network"), router.opened)
            assertEquals(listOf("Network"), headings)
        }

    @Test
    fun aLastPageThatTheUserMayNotSeeIsForgotten() =
        runTest {
            LastPlace.page = "network"
            hasServer = false
            showScreen("/settings")
            waitUntil { headings == listOf("Account") }
            assertEquals(listOf("/settings/account"), router.opened)
            assertEquals("account", LastPlace.page)
        }

    @Test
    fun unknownPagesAreToldApartFromRefusedOnes() =
        runTest {
            hasServer = false
            showScreen("/settings/nothing")
            assertContains(root.textContent.orEmpty(), "Page not found")
            router.navigate("/settings/network")
            waitUntil { "You can't change these settings" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "You can't change these settings")
            router.navigate("/settings/account/nothing")
            waitUntil { "Page not found" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Page not found")
        }

    @Test
    fun aThingIsOpenedAboveItsPage() =
        runTest {
            showScreen("/settings/integrations")
            waitUntil { "Lights" in root.textContent.orEmpty() }
            assertTrue(root.all("dialog").isEmpty())
            val page = root.all(".as-settings-page").single()

            router.navigate("/settings/integrations/webhook/lights")
            waitUntil { root.all("dialog").isNotEmpty() }
            val dialog = root.all("dialog").single()
            assertEquals<Any?>(page, root.all(".as-settings-page").single())

            dialog.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "Escape", bubbles = true, cancelable = true)))
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals("/settings/integrations", router.path)
            assertFalse(root.all("dialog").any())
        }

    @Test
    fun theFormOfANewSiteIsNotLostWithItsPage() =
        runTest {
            hasDownloads = true
            router.navigate("/settings/downloads/site/new")
            val changes = UnsavedChanges()
            show {
                CompositionLocalProvider(LocalUnsavedChanges provides changes) {
                    SettingsScreen(mapOf(ThingKind.SEARCH_SITE to FakeSitesPresenter()), policies)
                }
            }
            waitUntil { root.all("dialog .as-thing-main").isNotEmpty() }
            assertTrue(changes.canLeave("/settings/account") {})
            root.all("dialog .as-thing-main").first().click()
            waitUntil { root.all("dialog [type=submit]").isNotEmpty() }
            settle(50)
            assertFalse(changes.canLeave("/settings/account") {})
            changes.keepEditing()

            root.all("dialog [type=submit]").single().click()
            waitUntil { root.all("dialog").isEmpty() }
            assertEquals("/settings/downloads", router.path)
            assertTrue(changes.canLeave("/settings/account") {})
        }
}
