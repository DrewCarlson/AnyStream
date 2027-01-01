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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.models.Genre
import anystream.models.LibraryFilters
import anystream.models.LibraryQuery
import anystream.models.LibrarySort
import anystream.models.MediaKind
import anystream.models.TagId
import anystream.settle
import anystream.util.ExternalClickMask
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.px
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLSelectElement
import org.w3c.dom.asList
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowseComponentsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }

    private fun render(content: @Composable () -> Unit) = renderComposable(root) { content() }

    @AfterTest
    fun cleanUp() = root.remove()

    private fun press(key: String) {
        document.activeElement!!.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true, cancelable = true)))
    }

    @Test
    fun theMenuWorksWithTheKeyboard() =
        runTest {
            val chosen = mutableListOf<String>()
            val menu = ContextMenuState()
            render {
                Button({ id("opener") }) { Text("More") }
                menu.Render()
            }
            val opener = document.getElementById("opener") as HTMLElement
            val items = listOf("a", "b", "c").map { ContextMenuItem.action(it) { chosen += it } }

            menu.openFrom(opener, items)
            settle()
            assertEquals("a", document.activeElement!!.textContent)
            press("ArrowUp")
            assertEquals("c", document.activeElement!!.textContent)
            press("ArrowDown")
            press("ArrowDown")
            assertEquals("b", document.activeElement!!.textContent)
            (document.activeElement as HTMLElement).click()
            settle()
            assertEquals(listOf("b"), chosen)
            assertNull(root.querySelector("[role=menu]"))
            assertEquals(opener, document.activeElement)

            menu.openFrom(opener, items)
            settle()
            press("Escape")
            settle()
            assertNull(root.querySelector("[role=menu]"))
            assertEquals(opener, document.activeElement)
        }

    @Test
    fun theGridRendersOnlyAPartInTheOrderOfTheScreen() =
        runTest {
            var rendered = IntRange.EMPTY
            var jumpTarget by mutableStateOf<Int?>(null)
            render {
                VerticalGridScroller(
                    items = List(1000) { it },
                    attrs = {
                        style {
                            width(330.px)
                            height(200.px)
                        }
                    },
                    placeholderBody = {
                        Div({
                            style {
                                width(100.px)
                                height(50.px)
                            }
                        })
                    },
                    initialScrollTop = 5000,
                    onRendered = { rendered = it },
                    jumpTarget = jumpTarget,
                    onJumped = { jumpTarget = null },
                ) { Div({ classes("item") }) { Text(it.toString()) } }
            }
            settle()
            val scroller = root.firstElementChild as HTMLElement
            assertEquals(5000.0, scroller.scrollTop)
            // Row 100 is at the top, with one more row on both sides.
            assertEquals(297..317, rendered)
            assertEquals(rendered.map { it.toString() }, root.all(".item").map { it.textContent })

            scroller.scrollTop = 5050.0
            settle()
            assertEquals(300..320, rendered)
            assertEquals(rendered.map { it.toString() }, root.all(".item").map { it.textContent })

            jumpTarget = 601
            settle()
            assertEquals(10_000.0, scroller.scrollTop)
            assertNull(jumpTarget)
        }

    @Test
    fun aGridThatIsNarrowerThanAnItemHasOneColumn() =
        runTest {
            var rendered = IntRange.EMPTY
            var jumpTarget by mutableStateOf<Int?>(null)
            render {
                VerticalGridScroller(
                    items = List(1000) { it },
                    attrs = {
                        style {
                            width(60.px)
                            height(200.px)
                        }
                    },
                    placeholderBody = {
                        Div({
                            style {
                                width(100.px)
                                height(50.px)
                            }
                        })
                    },
                    onRendered = { rendered = it },
                    jumpTarget = jumpTarget,
                    onJumped = { jumpTarget = null },
                ) { Div({ classes("item") }) { Text(it.toString()) } }
            }
            settle()
            assertEquals("0", root.all(".item").firstOrNull()?.textContent)
            assertEquals(0, rendered.first)

            jumpTarget = 20
            settle()
            assertEquals(1000.0, (root.firstElementChild as HTMLElement).scrollTop)
            assertNull(jumpTarget)
        }

    @Test
    fun theGridScrollsWithItsHeader() =
        runTest {
            var jumpTarget by mutableStateOf<Int?>(null)

            @Composable
            fun Box(size: Int) =
                Div({
                    style {
                        width(100.px)
                        height(size.px)
                    }
                })
            render {
                VerticalGridScroller(
                    items = List(1000) { it },
                    attrs = {
                        style {
                            width(330.px)
                            height(200.px)
                        }
                    },
                    placeholderBody = { Box(50) },
                    jumpTarget = jumpTarget,
                    onJumped = { jumpTarget = null },
                    header = { Box(300) },
                ) { Div({ classes("item") }) { Text(it.toString()) } }
            }
            settle()
            assertEquals("0", root.all(".item").first().textContent)
            jumpTarget = 300
            settle()
            assertEquals(5300.0, (root.firstElementChild as HTMLElement).scrollTop)
            assertEquals("297", root.all(".item").first().textContent)
        }

    private val changes = mutableListOf<LibraryQuery>()
    private val filters = LibraryFilters(
        genres = listOf(Genre(TagId("drama"), "Drama", null)),
        decades = listOf(2010, 1990),
    )

    private fun renderControls(
        query: () -> LibraryQuery,
        onChange: (LibraryQuery) -> Unit,
    ) {
        render { ToasterContainer(remember { Toaster() }) { LibraryControls(MediaKind.MOVIE, query(), filters, onChange) } }
    }

    private fun button(name: String) = root.all("button").first { (it.getAttribute("aria-label") ?: it.textContent) == name }

    private suspend fun openFilters() {
        root.all("[aria-haspopup=dialog]").single().click()
        waitUntil { root.all("dialog").isNotEmpty() }
    }

    private fun options(group: String) = root.all("dialog [role=group][aria-label='$group'] button")

    @Test
    fun controlsChangeOneThingAtATime() =
        runTest {
            val query = LibraryQuery(watched = false)
            renderControls({ query }, changes::add)
            openFilters()
            // There is no content rating to choose from.
            assertEquals(listOf("Watched", "Genre", "Decade"), root.all("dialog h3").map { it.textContent })
            options("Genre").single().click()
            options("Decade").last().click()
            options("Watched").first().click()
            root.all("dialog button").first { it.textContent == "Clear all" }.click()
            button("Sort in descending order").click()
            val sort = root.all("select").single() as HTMLSelectElement
            sort.selectedIndex = sort.options.asList().indexOfFirst { it.textContent == "Length" }
            sort.dispatchEvent(Event("change", EventInit(bubbles = true)))
            assertEquals(
                listOf(
                    query.copy(genre = TagId("drama")),
                    query.copy(decade = 1990),
                    LibraryQuery(),
                    LibraryQuery(),
                    query.copy(descending = true),
                    query.copy(sort = LibrarySort.RUNTIME),
                ),
                changes,
            )
        }

    @Test
    fun aChoiceFromTheAddressStaysVisible() =
        runTest {
            renderControls({ LibraryQuery(contentRating = "PG") }, changes::add)
            openFilters()
            assertEquals(listOf("PG" to "true"), options("Age rating").map { it.textContent to it.getAttribute("aria-pressed") })
        }

    @Test
    fun activeFiltersAreTakenBackOneByOneOrAllAtOnce() =
        runTest {
            var query by mutableStateOf(LibraryQuery(genre = TagId("drama"), decade = 1990, watched = false))
            renderControls({ query }) { query = it }

            fun chips() = root.all("[aria-label='Active filters'] button").map { it.textContent }
            assertEquals(listOf("Unwatched", "Drama", "1990s", "Clear all"), chips())
            assertEquals("Filter, 3 active", root.all("[aria-haspopup=dialog]").single().getAttribute("aria-label"))
            button("Remove Drama").click()
            settle()
            assertEquals(LibraryQuery(decade = 1990, watched = false), query)
            assertEquals(listOf("Unwatched", "1990s", "Clear all"), chips())
            button("Clear all").click()
            settle()
            assertEquals(LibraryQuery(), query)
            assertEquals(emptyList(), chips())
        }

    @Test
    fun theFiltersStayOpenWhileTheyAreChosen() =
        runTest {
            var query by mutableStateOf(LibraryQuery())
            renderControls({ query }) { query = it }
            openFilters()
            options("Decade").last().click()
            settle()
            options("Genre").single().click()
            settle()
            assertEquals(LibraryQuery(genre = TagId("drama"), decade = 1990), query)
            // Pressing it again takes it back.
            options("Decade").last().click()
            settle()
            assertEquals(LibraryQuery(genre = TagId("drama")), query)
            root.all("dialog button").first { it.textContent == "Done" }.click()
            waitUntil { root.all("dialog").isEmpty() }
            assertTrue(root.all("dialog").isEmpty())
        }

    @Test
    fun theOrderShowsWhatWasChosenOutsideOfIt() =
        runTest {
            var query by mutableStateOf(LibraryQuery())
            renderControls({ query }) { query = it }
            val sort = root.all("select").single() as HTMLSelectElement
            // The browser ignores the selected attribute of options that were chosen by hand.
            sort.selectedIndex = sort.options.asList().indexOfFirst { it.textContent == "Length" }
            sort.dispatchEvent(Event("change", EventInit(bubbles = true)))
            settle()
            assertEquals(LibrarySort.RUNTIME, query.sort)
            query = LibraryQuery()
            settle()
            assertEquals("Title", sort.options.asList()[sort.selectedIndex].textContent)
        }

    @Test
    fun aModifierKeyLeavesALinkToTheBrowser() {
        val router = FakeRouter()
        render { LinkedText("/media/a", router) { Text("Title") } }
        val link = root.querySelector("a") as HTMLElement

        fun click(options: MouseEventInit): Boolean {
            val event = MouseEvent("click", options)
            var isTaken = false
            // The test page must stay where it is.
            val prevent = { it: Event ->
                isTaken = it.defaultPrevented
                it.preventDefault()
            }
            document.addEventListener("click", prevent)
            link.dispatchEvent(event)
            document.removeEventListener("click", prevent)
            return isTaken
        }
        assertFalse(click(MouseEventInit(metaKey = true, bubbles = true, cancelable = true)))
        assertFalse(click(MouseEventInit(ctrlKey = true, bubbles = true, cancelable = true)))
        assertEquals(emptyList(), router.opened)
        assertTrue(click(MouseEventInit(bubbles = true, cancelable = true)))
        assertEquals(listOf("/media/a"), router.opened)
    }

    @Test
    fun aClickInsideOfADropdownIsNotOutside() {
        val dropdown = document.createElement("button").also { root.appendChild(it) } as HTMLElement
        var outside = 0
        val mask = ExternalClickMask(root as HTMLElement) { outside++ }
        mask.attachListener()
        val farAway = MouseEventInit(clientX = -1, clientY = -1, bubbles = true)
        dropdown.dispatchEvent(MouseEvent("click", farAway))
        assertEquals(0, outside)
        document.body!!.dispatchEvent(MouseEvent("click", farAway))
        assertEquals(1, outside)
        mask.detachListener()
    }

    @Test
    fun theSearchBarOffersToTryAgain() {
        var retries = 0
        render { SearchDropdown(SearchDropdownState.Failed, "alien", {}, onRetry = { retries++ }) }
        assertTrue("Check your connection" in root.querySelector("[role=alert]")!!.textContent!!)
        root.all("button").single().click()
        assertEquals(1, retries)
    }

    @Test
    fun theSearchBarOffersNothingWhenNothingIsFound() {
        render { FakeApp(FakeServer().client, FakeRouter()) { SearchDropdown(SearchDropdownState.Empty, "alien", {}, {}) } }
        assertTrue("No results" in root.textContent!!)
        assertEquals(emptyList(), root.all("a, button"))
    }

    @Test
    fun aRowWithoutItemsHasNoTitle() {
        render { MediaShelf("Next up", emptyList<String>(), key = { it }) { Text(it) } }
        assertEquals("", root.textContent)
    }
}
