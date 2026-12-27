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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeServer
import anystream.PathRouter
import anystream.all
import anystream.components.CardLink
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private const val FORM = "/settings/integrations/webhook/1"

class UnsavedChangesTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val original = window.location.pathname + window.location.search
    private val server = FakeServer()
    private val changes = UnsavedChanges()
    private val pages = PathRouter(FORM)
    private var hasChanges by mutableStateOf(true)
    private var composition: Composition? = null
    private var discarded = 0
    private var isShownOnce = false

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        window.history.replaceState(null, "", original)
    }

    private fun show() {
        val router = GuardedRouter(pages, changes)
        composition = renderComposable(root) {
            changes.WatchBrowser()
            CompositionLocalProvider(LocalUnsavedChanges provides changes) {
                FakeApp(server.client, router) {
                    CardLink("/home", {}) { Text("Home") }
                    CardLink("/settings/network#streaming.remote_max_mbps", {}) { Text("Limit") }
                    HoldUnsavedChanges(hasChanges, FORM, isShownOnce) { discarded++ }
                    UnsavedChangesDialog(changes)
                }
            }
        }
    }

    private suspend fun answer(button: String) {
        waitUntil { document.body!!.all("dialog button").any { it.textContent == button } }
        document.body!!
            .all("dialog button")
            .single { it.textContent == button }
            .click()
        waitUntil { changes.wanted == null }
        settle()
    }

    private fun click(link: String) = root.all("a").single { it.textContent == link }.click()

    @Test
    fun linksAskBeforeTheyLeave() =
        runTest {
            show()
            click("Home")
            assertEquals(FORM, pages.path)
            answer("Keep editing")
            assertEquals(FORM, pages.path)
            assertEquals(0, discarded)

            click("Home")
            answer("Discard")
            assertEquals("/home", pages.path)
            assertEquals(1, discarded)
        }

    @Test
    fun aLinkToASettingStillLeadsToItAfterwards() =
        runTest {
            show()
            click("Limit")
            answer("Discard")
            assertEquals("/settings/network", pages.path)
            assertEquals("streaming.remote_max_mbps", SettingsPlace.current.id)
        }

    @Test
    fun nothingIsAskedWithoutChangesOrOnTheSamePage() =
        runTest {
            show()
            assertTrue(changes.canLeave("$FORM#name") { })
            hasChanges = false
            settle()
            click("Home")
            assertEquals("/home", pages.path)
            assertEquals(0, discarded)
        }

    private val address get() = window.location.pathname

    /** In front of [FORM] and behind it. */
    private fun openPages() {
        window.history.pushState(null, "", "/unsaved-before")
        window.history.pushState(null, "", FORM)
        window.history.pushState(null, "", "/unsaved-after")
    }

    private suspend fun go(steps: Int) {
        window.history.go(steps)
        waitUntil { changes.wanted != null }
        settle()
    }

    @Test
    fun theButtonsOfTheBrowserAskToo() =
        runTest {
            openPages()
            window.history.back()
            waitUntil { address == FORM }
            show()
            settle()

            go(-1)
            assertEquals(FORM, address)
            answer("Keep editing")
            assertEquals(FORM, address)

            go(-1)
            answer("Discard")
            waitUntil { address == "/unsaved-before" }
            assertEquals("/unsaved-before", address)
        }

    @Test
    fun goingBackDoesNotLoseASecretThatIsShownOnce() =
        runTest {
            isShownOnce = true
            openPages()
            window.history.back()
            waitUntil { address == FORM }
            show()
            settle()

            go(-1)
            assertEquals(FORM, address)
            answer("Go back")
            assertEquals(FORM, address)

            go(-1)
            answer("Close")
            waitUntil { address == "/unsaved-before" }
            assertEquals("/unsaved-before", address)
        }

    @Test
    fun goingForwardAsksToo() =
        runTest {
            openPages()
            window.history.back()
            waitUntil { address == FORM }
            show()
            settle()

            go(1)
            assertEquals(FORM, address)
            answer("Discard")
            waitUntil { address == "/unsaved-after" }
            assertEquals("/unsaved-after", address)
        }
}
