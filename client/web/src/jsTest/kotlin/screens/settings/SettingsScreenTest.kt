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

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.Permission
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class SettingsScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private val entries get() = root.all("nav[aria-label='Settings'] a")

    private val addresses get() = entries.map { it.getAttribute("href").orEmpty().substringAfterLast("/settings/") }

    private fun check(
        permission: Permission,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.session.writePermissions(setOf(permission))
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { SettingsOverview() } }
            waitUntil { entries.isNotEmpty() }
            block()
        }

    @Test
    fun viewersOnlySeeWhatIsAboutThem() =
        check(Permission.ViewCollection) {
            assertEquals(listOf("account", "profiles", "home", "playback", "subtitles", "history"), addresses)
            assertFalse("Server" in root.querySelector("nav")!!.textContent.orEmpty())
        }

    @Test
    fun whoManagesLibrariesSeesTheirSections() =
        check(Permission.ManageCollection) {
            assertEquals(listOf("activity", "library", "conversion"), addresses.drop(6))
        }

    @Test
    fun theSearchFindsWhatIsOnAPage() =
        check(Permission.Global) {
            assertEquals(16, addresses.size)
            assertContains(addresses, "downloads")
            assertEquals(listOf("server", "activity", "library"), addresses.drop(6).take(3))
            val search = root.querySelector("nav input") as HTMLInputElement
            search.value = "webhook"
            search.dispatchEvent(Event("input", js("({ bubbles: true })")))
            waitUntil { entries.size == 1 }
            assertEquals(listOf("integrations"), addresses)
            assertContains(entries.single().textContent.orEmpty(), "Webhooks")

            search.value = "nowhere"
            search.dispatchEvent(Event("input", js("({ bubbles: true })")))
            waitUntil { entries.isEmpty() }
            assertContains(root.querySelector("nav [role=status]")!!.textContent.orEmpty(), "Nothing found")
        }
}
