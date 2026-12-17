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
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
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
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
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

    private fun items() = root.all(".as-sidebar a.as-sidenav-item").map { it.textContent.orEmpty() }

    @Test
    fun aPageIsOnlySelectedWithWhatIsBelowIt() {
        listOf("/library/1", "/library/1?sort=added", "/library/1/collections").forEach { assertTrue(isOnPage(it, "/library/1"), it) }
        listOf("/library/10", "/library", "/home").forEach { assertFalse(isOnPage(it, "/library/1"), it) }
    }

    @Test
    fun theMenuHasThePagesOfTheUser() =
        runTest {
            openMenu(setOf(Permission.ViewCollection))
            assertEquals(listOf("Home", "Search", "Series", "Playlists", "Settings"), items())
            root.all(".as-sidenav-account").single().click()
            settle()
            val entries = root.all("[role=menuitem]").map { it.textContent.orEmpty() }
            assertEquals(listOf("Switch profile", "Problem reports", "Help", "Sign out"), entries)
        }

    @Test
    fun managingIsSeparate() =
        runTest {
            openMenu(setOf(Permission.Global))
            assertEquals(listOf("Home", "Search", "Series", "Playlists", "Downloads", "Problem reports", "Settings"), items())
            assertEquals(listOf("Libraries", "Lists", "Manage"), root.all(".as-sidebar-heading").map { it.textContent.orEmpty() })
        }

    @Test
    fun theCollapsedMenuOnlyHasIcons() =
        runTest {
            openMenu(setOf(Permission.ViewCollection))
            root.all("[aria-label='Collapse the menu']").single().click()
            settle()
            val items = root.all(".as-sidebar a.as-sidenav-item")
            assertTrue(items.all { it.textContent.isNullOrEmpty() })
            assertEquals(listOf("Home", "Search", "Series", "Playlists", "Settings"), items.map { it.getAttribute("aria-label") })
            assertEquals("false", localStorage.getItem("menu_expanded"))

            items.first().dispatchEvent(MouseEvent("mouseover", MouseEventInit(bubbles = true)))
            waitUntil { document.querySelector(".tooltip-inner") != null }
            assertEquals("Home", document.querySelector(".tooltip-inner")?.textContent)
        }

    @Test
    fun phonesOpenTheMenuFromTheirTabs() {
        composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { TabBar(navigation) } }
        assertEquals(listOf("Home", "Search", "Menu"), root.all(".as-tabbar-item").map { it.textContent.orEmpty() })
        root.all("button").single().click()
        assertTrue(navigation.open)
    }
}
