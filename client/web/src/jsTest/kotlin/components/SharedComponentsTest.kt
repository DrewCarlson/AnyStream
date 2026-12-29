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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.MetadataId
import anystream.screens.settings.SettingRow
import anystream.screens.settings.SettingsGroup
import anystream.screens.settings.sections.SelectRow
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.Element
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.FocusEvent
import org.w3c.dom.events.FocusEventInit
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class SharedComponentsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private var composition: Composition? = null

    private fun render(content: @Composable () -> Unit) {
        composition = renderComposable(root) { content() }
    }

    private fun tooltips() = document.body!!.all(".tooltip-inner").map { it.textContent }

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    @Test
    fun theTooltipOfAnIconButtonTellsWhatItDoesNow() =
        runTest {
            var isSaved by mutableStateOf(false)
            render {
                IconButton("bi-bookmark", if (isSaved) "Remove from watchlist" else "Add to watchlist") { isSaved = !isSaved }
            }
            val button = root.all("button").single()
            button.click()
            settle()
            assertEquals("Remove from watchlist", button.getAttribute("aria-label"))
            button.dispatchEvent(MouseEvent("mouseover", MouseEventInit(bubbles = true)))
            waitUntil { tooltips().isNotEmpty() }
            assertEquals(listOf<String?>("Remove from watchlist"), tooltips())
            button.click()
            waitUntil { tooltips().isEmpty() }
            assertEquals(emptyList(), tooltips())
        }

    private fun press(key: String) {
        document.body!!.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true)))
    }

    private fun release(key: String) {
        document.body!!.dispatchEvent(KeyboardEvent("keyup", KeyboardEventInit(key = key, bubbles = true)))
    }

    /** The browser only sends them to a window that has the focus itself. */
    private fun Element.focusEvent(type: String) = dispatchEvent(FocusEvent(type, FocusEventInit(bubbles = true)))

    @Test
    fun aTooltipDoesNotComeBackWithTheFocusAfterADialog() =
        runTest {
            var isOpen by mutableStateOf(false)
            render {
                FakeApp(FakeServer().client, FakeRouter()) {
                    IconButton("bi-display", "Devices") { isOpen = true }
                    if (isOpen) Dialog("Devices", { isOpen = false }) { Text("None") }
                }
            }
            val button = root.all("button").single()
            button.dispatchEvent(MouseEvent("mouseover", MouseEventInit(bubbles = true)))
            waitUntil { tooltips().isNotEmpty() }
            button.focus()
            button.focusEvent("focusin")
            button.click()
            settle()
            button.dispatchEvent(MouseEvent("mouseout", MouseEventInit(bubbles = true)))
            waitUntil { tooltips().isEmpty() }
            press("Escape")
            isOpen = false
            settle()
            button.focusEvent("focusin")
            settle(300)
            assertEquals<Any?>(button, document.activeElement)
            assertEquals(emptyList(), tooltips())
        }

    @Test
    fun aTooltipIsShownWhileTheKeyboardIsOnTheButton() =
        runTest {
            render {
                IconButton("bi-display", "Devices") {}
                IconButton("bi-search", "Search") {}
            }
            val (first, second) = root.all("button")
            press("Tab")
            first.focusEvent("focusin")
            release("Tab")
            waitUntil { tooltips().isNotEmpty() }
            settle(300)
            assertEquals(listOf<String?>("Devices"), tooltips())
            first.focusEvent("focusout")
            second.focusEvent("focusin")
            waitUntil { tooltips().isEmpty() }
            settle(300)
            assertEquals(emptyList(), tooltips())
        }

    @Test
    fun aButtonCanDisappearWhileItsTooltipFades() =
        runTest {
            val errors = mutableListOf<String>()
            val listener: (Event) -> Unit = { errors += it.asDynamic().message as String }
            window.addEventListener("error", listener)
            var isShown by mutableStateOf(true)
            render { if (isShown) IconButton("bi-x-lg", "Close") {} }
            val button = root.all("button").single()
            button.dispatchEvent(MouseEvent("mouseover", MouseEventInit(bubbles = true)))
            waitUntil { tooltips().isNotEmpty() }
            button.click()
            isShown = false
            waitUntil { tooltips().isEmpty() }
            settle(500)
            window.removeEventListener("error", listener)
            assertEquals(emptyList(), errors)
            assertEquals(emptyList(), tooltips())
        }

    @Test
    fun aSliderIsStillTheSameWhileItsTextChanges() =
        runTest {
            var text by mutableStateOf("Page 1")
            render { RangeInput(text) { attr("aria-label", "Page") } }
            val input = root.all("input").single()
            assertEquals("Page 1", input.getAttribute("aria-valuetext"))
            // Compose would remove it together with the type.
            input.setAttribute("data-kept", "")
            text = "Page 2"
            waitUntil { input.getAttribute("aria-valuetext") == "Page 2" }
            assertEquals("Page 2", input.getAttribute("aria-valuetext"))
            assertTrue(input.hasAttribute("data-kept"))
        }

    @Test
    fun aChoiceThatWasNotSavedIsTakenBack() =
        runTest {
            var isSaving by mutableStateOf(false)
            render { SelectRow("Audio", null, listOf("a" to "A", "b" to "B"), "a", !isSaving) { isSaving = true } }
            val select = root.all("select").single() as HTMLSelectElement
            select.selectedIndex = 1
            select.dispatchEvent(Event("change", EventInit(bubbles = true)))
            waitUntil { select.disabled }
            assertEquals(1, select.selectedIndex)
            isSaving = false
            waitUntil { select.selectedIndex == 0 }
            assertEquals(0, select.selectedIndex)
        }

    @Test
    fun theLinkOfAMessageStaysInTheApp() {
        val router = FakeRouter()
        val toaster = Toaster().also { it.router = router }
        toaster.show("Saved", action = ToastAction("Open", "/collections/a"))
        render { ToasterContainer(toaster) {} }
        root.all(".as-toast-action").single().click()
        assertEquals(listOf("/collections/a"), router.opened)
        assertEquals(emptyList(), toaster.messages.toList())
    }

    @Test
    fun theOverflowMenuOnlySeparatesGroupsWithEntries() =
        runTest {
            val chosen = mutableListOf<String>()

            fun group(vararg labels: String) = labels.map { ContextMenuItem.action(it) { chosen += it } }
            render {
                OverflowMenu(
                    listOf(group("a"), emptyList(), group("b") + ContextMenuItem.link("c", "https://test.invalid/"), emptyList()),
                )
            }
            val button = root.all("button").single()
            button.click()
            settle()
            val menu = root.all("[role=menu]").single()
            assertEquals(listOf("a", "|", "b", "c"), menu.all("[role]").map { it.textContent.orEmpty().ifEmpty { "|" } })
            menu.all("[role=menuitem]")[1].click()
            settle()
            assertEquals(listOf("b"), chosen)
            assertEquals(emptyList(), root.all("[role=menu]"))
            button.click()
            settle()
            button.click()
            settle()
            assertEquals(emptyList(), root.all("[role=menu]"))
        }

    @Test
    fun anEmptyOverflowMenuHasNoButton() {
        render { OverflowMenu(listOf(emptyList(), emptyList())) }
        assertEquals(emptyList(), root.all("button"))
    }

    @Test
    fun anErrorOnlyOffersToTryAgainWhenThatCanHelp() {
        var retries = 0
        render {
            ErrorState("Couldn't load this library") { retries++ }
            ErrorState("This library doesn't exist", body = null, onRetry = null)
        }
        assertEquals(2, root.all("[role=alert]").size)
        root.all("button").single().click()
        assertEquals(1, retries)
    }

    @Test
    fun aCoverHasAtMostFourPosters() {
        val server = FakeServer()
        val ids = List(5) { MetadataId("movie$it") }
        render {
            FakeApp(server.client, FakeRouter()) {
                PosterCover(ids, "bi-film")
                PosterCover(ids.take(1), "bi-film")
                PosterCover(emptyList(), "bi-film")
            }
        }
        assertEquals(listOf("4", "1", "0"), root.all(".as-cover").map { it.getAttribute("data-count").orEmpty() })
        assertEquals(listOf(4, 1, 0), root.all(".as-cover").map { it.all("img").size })
        assertNotNull(root.all(".as-cover").last().querySelector(".bi-film"))
    }

    @Test
    fun aSettingIsTheLabelOfItsControlUnlessThatHasItsOwn() {
        render {
            SettingsGroup("On this device") {
                SettingRow("Quality", "Uses less data") { Text("control") }
                SettingRow("History", isField = false) { Text("button") }
            }
        }
        assertEquals("QualityUses less datacontrol", root.all("label").single().textContent)
        val group = root.all("section").single()
        assertEquals("On this device", document.getElementById(group.getAttribute("aria-labelledby")!!)?.textContent)
    }
}
