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
package anystream.components.settings

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.presentation.settings.things.FakeSites
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.ThingsModel
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.events.Event
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class ThingListTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null
    private val calls = mutableListOf<String>()

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun check(
        model: ThingsModel,
        isAddFirst: Boolean = false,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            composition = renderComposable(root) {
                FakeApp(FakeServer().client, FakeRouter()) {
                    Div({ classes("as-settings-group", "test") }) {
                        ThingList(model.copy(onRetry = { calls += "retry" }), onOpen = { calls += it }, isAddFirst = isAddFirst)
                    }
                }
            }
            waitUntil { root.all(".test > *").isNotEmpty() }
            block()
        }

    private val text get() = root.textContent.orEmpty()

    @Test
    fun thingsAreOpenedAndHaveMenus() =
        check(FakeThings.list) {
            assertEquals(FakeThings.items.size, root.all(".as-thing").size)
            // The invite has nothing more to see.
            assertEquals(FakeThings.items.size - 1, root.all("button.as-thing-main").size)
            root.all("button.as-thing-main").first().click()
            assertEquals(listOf("lights"), calls)
            root.all("[aria-label='More options for Lights']").single().click()
            waitUntil { document.querySelector("[role=menu]") != null }
            assertContains(document.querySelector("[role=menu]")?.textContent.orEmpty(), "Send a test")
            assertContains(text, "Restart the server to restore the backup of 27 December.")
            assertContains(text, "Add webhook")
            assertContains(text, "Look for new ones")
            assertEquals("No answer", root.all(".as-text-warning").single().textContent)
        }

    @Test
    fun anEmptyListSaysWhatItIsFor() =
        check(FakeThings.list.copy(items = emptyList(), banner = null)) {
            assertContains(text, "No webhooks")
            assertContains(text, "Webhooks tell other apps what happens here.")
            assertContains(text, "Add webhook")
        }

    @Test
    fun anEmptyListOfManyHasAButton() =
        check(FakeSites.emptyList.copy(add = FakeThings.action("add", "Add a site") { calls += "add" }), isAddFirst = true) {
            assertContains(text, "No sites yet")
            root.all("button").single().click()
            assertEquals(listOf("add"), calls)
        }

    @Test
    fun addingIsAboveALongList() =
        check(FakeSites.list, isAddFirst = true) {
            assertEquals<String?>("Add a site", root.all("button").first().textContent)
            assertEquals(1, root.all("button").count { it.textContent == "Add a site" })
            assertEquals(FakeSites.accounts.size, root.all(".as-thing").size)
        }

    @Test
    fun aListThatCouldNotBeLoadedIsNotEmpty() =
        check(FakeThings.list.copy(items = null, hasFailed = true, banner = null)) {
            assertFalse("No webhooks" in text)
            root.all("button").single { it.textContent == "Try again" }.click()
            assertEquals(listOf("retry"), calls)
        }

    @Test
    fun aListThatIsLoadedIsNotEmpty() =
        check(FakeThings.list.copy(items = null, banner = null)) {
            assertEquals(1, root.all(".as-loading").size)
            assertFalse("No webhooks" in text)
        }

    @Test
    fun whatIsForbiddenHasNothingToSee() =
        check(FakeThings.list.copy(items = null, isForbidden = true)) {
            assertEquals(1, root.all(".as-settings-group > .as-things-forbidden").size)
            assertEquals("", root.all(".test").single().textContent)
        }

    @Test
    fun isLoadedAgainWhenThePageIsBackInFront() =
        check(FakeThings.list) {
            document.dispatchEvent(Event("visibilitychange"))
            assertEquals(listOf("retry"), calls)
        }
}
