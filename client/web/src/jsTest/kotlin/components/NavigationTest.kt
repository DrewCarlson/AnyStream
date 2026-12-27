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
package anystream.components

import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.PathRouter
import anystream.WindowWidth
import anystream.all
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.MutationObserver
import org.w3c.dom.MutationObserverInit
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NavigationTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val navigation = MobileNavigationState().apply { mobile = false }
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        localStorage.clear()
    }

    private suspend fun openMenu(permissions: Set<Permission>) {
        localStorage.setItem("menu_expanded", "true")
        server.session.writePermissions(permissions)
        server.bodies["/api/library"] = json.encodeToString(listOf(Library(LibraryId("tv"), MediaKind.TV, "Series")))
        server.client.library.getLibraries()
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) {
                CompositionLocalProvider(LocalMobileNavigation provides navigation) { SideMenu() }
            }
        }
        waitUntil { "Series" in items() }
        settle()
    }

    private fun items() = root.all(".as-sidebar a.as-sidenav-item").map { it.getAttribute("aria-label") ?: it.textContent.orEmpty() }

    private fun press(
        key: String,
        isShift: Boolean = false,
    ) {
        val target = document.activeElement ?: document.body!!
        target.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, shiftKey = isShift, bubbles = true, cancelable = true)))
    }

    @Test
    fun aPageIsOnlySelectedWithWhatIsBelowIt() {
        listOf("/library/1", "/library/1?sort=added", "/library/1/collections").forEach { assertTrue(isOnPage(it, "/library/1"), it) }
        listOf("/library/10", "/library", "/home").forEach { assertFalse(isOnPage(it, "/library/1"), it) }
    }

    @Test
    fun theMenuHasThePagesOfTheUser() =
        runTest {
            openMenu(setOf(Permission.ViewCollection))
            assertEquals(listOf("Home", "Search", "Series", "Watchlist", "Playlists", "History", "Settings, User"), items())
        }

    @Test
    fun managingIsBelowTheLists() =
        runTest {
            openMenu(setOf(Permission.Global))
            val below = root.all(".as-sidebar-footer a.as-sidenav-item").map { it.getAttribute("href") }
            assertEquals(listOf("/downloads", "/settings/overview", "/settings"), below)
            assertEquals(listOf("Libraries", "Lists"), root.all(".as-sidebar-heading").map { it.textContent.orEmpty() })
        }

    @Test
    fun theCollapsedMenuOnlyHasIcons() =
        runTest {
            openMenu(setOf(Permission.ViewCollection))
            root.all("[aria-label='Collapse menu']").single().click()
            settle()
            assertTrue(root.all(".as-sidebar .as-sidenav-label").isEmpty())
            assertEquals(listOf("Home", "Search", "Series", "Watchlist", "Playlists", "History", "Settings"), items())
            assertEquals("false", localStorage.getItem("menu_expanded"))

            root
                .all(".as-sidebar a.as-sidenav-item")
                .first()
                .dispatchEvent(MouseEvent("mouseover", MouseEventInit(bubbles = true)))
            waitUntil { document.querySelector(".tooltip-inner") != null }
            assertEquals("Home", document.querySelector(".tooltip-inner")?.textContent)
        }

    private var isSettings by mutableStateOf(false)

    private fun showPanes() {
        composition = renderComposable(root) {
            MenuPane(
                isSettings = isSettings,
                main = { A("#main", { classes("as-menu-settings") }) { Text("Settings") } },
                settings = { A("#page", { attr("aria-current", "page") }) { Text("Account") } },
            )
        }
    }

    private val panes get() = root.all(".as-menu-pane")

    @Test
    fun theSettingsTakeThePlaceOfTheMenuAndTheFocusGoesAlong() =
        runTest {
            if (prefersReducedMotion()) return@runTest
            showPanes()
            root.all("a").single().focus()
            isSettings = true
            waitUntil { panes.size == 2 }
            assertEquals(listOf(true, false), panes.map { it.hasAttribute("inert") })
            waitUntil { panes.size == 1 }
            assertEquals("Account", panes.single().textContent)
            waitUntil { document.activeElement?.textContent == "Account" }
            assertEquals("Account", document.activeElement?.textContent)

            isSettings = false
            waitUntil { document.activeElement?.textContent == "Settings" }
            assertEquals("Settings", document.activeElement?.textContent)
            waitUntil { panes.size == 1 }
            assertEquals("Settings", panes.single().textContent)
        }

    @Test
    fun theFocusStaysWhereItIsOutsideOfTheMenu() =
        runTest {
            showPanes()
            val field = document.createElement("input") as HTMLElement
            root.parentElement!!.appendChild(field)
            try {
                field.focus()
                isSettings = true
                waitUntil { panes.singleOrNull()?.textContent == "Account" }
                settle()
                assertEquals<Any?>(field, document.activeElement)
            } finally {
                field.remove()
            }
        }

    @Test
    fun withReducedMotionTheMenuChangesAtOnce() =
        runTest {
            val original = window.asDynamic().matchMedia
            window.asDynamic().matchMedia = { _: String -> js("({ matches: true })") }
            try {
                var most = 0
                val observer = MutationObserver { _, _ -> most = maxOf(most, panes.size) }
                showPanes()
                observer.observe(root, MutationObserverInit(childList = true, subtree = true))
                isSettings = true
                waitUntil { panes.singleOrNull()?.textContent == "Account" }
                observer.disconnect()
                assertEquals("Account", panes.single().textContent)
                assertEquals(1, most)
            } finally {
                window.asDynamic().matchMedia = original
            }
        }

    @Test
    fun narrowWindowsHaveTheMenuInADrawer() =
        runTest {
            val width = WindowWidth(390)
            try {
                val router = PathRouter("/home")
                composition = renderComposable(root) {
                    FakeApp(server.client, router) {
                        ResponsiveNavigation(hasMenu = true, menu = { SideMenu() }) { Navbar() }
                    }
                }
                val panel = root.all("#primary-navigation").single()
                val button = root.all(".as-topbar-menu").single()
                assertTrue(panel.hasAttribute("inert"))
                assertTrue(root.all(".as-tabbar").isEmpty())

                // The first page closes the menu.
                settle()
                button.focus()
                button.click()
                waitUntil { panel.contains(document.activeElement) }
                assertFalse(panel.hasAttribute("inert"))
                assertEquals("Home", document.activeElement?.textContent)
                assertTrue(root.all(".as-app-main").single().hasAttribute("inert"))

                val close = root.all("#close-navigation").single()
                close.focus()
                press("Tab", isShift = true)
                assertEquals("Settings, User", document.activeElement?.getAttribute("aria-label"))
                press("Tab")
                assertEquals<Any?>(close, document.activeElement)

                press("Escape")
                waitUntil { document.activeElement == button }
                assertEquals<Any?>(button, document.activeElement)
                assertTrue(panel.hasAttribute("inert"))

                button.click()
                waitUntil { !panel.hasAttribute("inert") }
                root.all(".as-sidebar a[href*='/history']").single().click()
                waitUntil { panel.hasAttribute("inert") }
                assertEquals("/history", router.path)
                assertTrue(panel.hasAttribute("inert"))

                width.change(1440)
                window.dispatchEvent(Event("resize"))
                waitUntil { root.all(".as-topbar-menu").isEmpty() }
                assertTrue(root.all(".as-topbar-menu, #close-navigation").isEmpty())
            } finally {
                width.restore()
            }
        }
}
