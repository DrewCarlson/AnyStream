/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.components.rememberContextMenuState
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TagId
import anystream.models.api.Book
import anystream.models.api.BookAuthor
import anystream.models.api.BookChapter
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReadingProgress
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.ReadingPosition
import anystream.presentation.music.MusicState
import anystream.settle
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.test.runTest
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLIFrameElement
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import org.w3c.dom.events.MouseEvent
import org.w3c.dom.events.MouseEventInit
import org.w3c.dom.events.WheelEvent
import org.w3c.dom.events.WheelEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BookScreensTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private val positions = mutableListOf<ReadingPosition>()
    private val book = Book(MetadataId("a"), "A Book", "Author", "Saga & Co", "2")
    private var composition: Composition? = null

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
        // The size of the text.
        localStorage.clear()
    }

    private fun render(content: @Composable () -> Unit) {
        composition = renderComposable(root) { FakeApp(server.client, router) { content() } }
    }

    private fun file(format: BookFormat) = BookFile(MediaLinkId("file"), format, "a", length = 3)

    private fun place() = root.querySelector(".as-reader-place")?.textContent

    private suspend fun press(key: String) {
        document.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true)))
        settle()
    }

    @Test
    fun theKeysTurnPagesInTheDirectionOfTheBook() =
        runTest {
            val opened = OpenBookResponse(book, file(BookFormat.COMIC), "/missing", pageUrl = "/missing/")
            var isRightToLeft by mutableStateOf(false)
            render {
                BookReaderScreen(
                    BookReaderScreenModel.Loaded(
                        opened = opened,
                        start = ReadingPosition(1),
                        onPositionChange = positions::add,
                        isRightToLeft = isRightToLeft,
                        onRightToLeftChange = { isRightToLeft = it },
                    ),
                )
            }
            settle()
            assertEquals("2 / 3", place())
            press("ArrowRight")
            press("ArrowRight")
            assertEquals("3 / 3", place())
            root.all("[aria-label='Read right to left']").single().click()
            settle()
            press("ArrowRight")
            assertEquals("2 / 3", place())
            assertEquals(listOf(2, 1), positions.map(ReadingPosition::position))
        }

    @Test
    fun twoPagesOfAComicAreTurnedTogether() =
        runTest {
            // The browser of the tests can have any size.
            val query = window.matchMedia("(min-width: 860px) and (orientation: landscape)")
            if (!query.matches) return@runTest
            val opened =
                OpenBookResponse(book, BookFile(MediaLinkId("file"), BookFormat.COMIC, "a", length = 4), "/missing", pageUrl = "/missing/")
            var style by mutableStateOf(ReaderStyle())
            render {
                BookReaderScreen(
                    BookReaderScreenModel.Loaded(opened, ReadingPosition(0), positions::add, style = style, onStyleChange = { style = it }),
                )
            }
            settle()
            root.all("[aria-label='Two pages']").single().click()
            settle()
            assertEquals("1 / 4", place())
            press("ArrowRight")
            assertEquals("2–3 / 4", place())
            assertEquals(2, root.all(".as-reader-picture").size)
            press("ArrowRight")
            assertEquals("4 / 4", place())
            assertEquals(listOf(1, 3), positions.map(ReadingPosition::position))
            root.all("[aria-label='Two pages']").single().click()
            settle()
            press("ArrowLeft")
            assertEquals("3 / 4", place())
        }

    @Test
    fun theWheelZoomsAndAPressedMouseMovesThePage() =
        runTest {
            val opened = OpenBookResponse(book, file(BookFormat.COMIC), "/missing", pageUrl = "/missing/")
            render { BookReaderScreen(BookReaderScreenModel.Loaded(opened, ReadingPosition(1), positions::add)) }
            settle()
            val content = root.querySelector(".as-reader-content") as HTMLElement
            // The styles aren't part of the tests.
            content.style.cssText = "height: 200px; width: 300px"

            fun page() = root.querySelector(".as-reader-page") as HTMLElement

            fun zoom() = page().style.getPropertyValue("--zoom").toDouble()

            suspend fun wheel(
                distance: Double,
                hasCtrl: Boolean = false,
            ): Boolean {
                val event = WheelEvent("wheel", WheelEventInit(deltaY = distance, ctrlKey = hasCtrl, bubbles = true, cancelable = true))
                page().dispatchEvent(event)
                settle()
                return event.defaultPrevented
            }

            fun mouse(
                type: String,
                x: Int,
                isPressed: Boolean = true,
            ) = MouseEvent(type, MouseEventInit(clientX = x, buttons = if (isPressed) 1 else 0, bubbles = true, cancelable = true))
            assertTrue(wheel(-300.0))
            assertTrue(zoom() > 1.5)
            wheel(-5_000.0)
            assertEquals(4.0, zoom())

            page().style.cssText = "--zoom: 4; overflow: auto; width: 300px; height: 200px"
            (page().firstElementChild as HTMLElement).style.cssText = "width: 1200px; height: 800px"
            page().scrollLeft = 100.0
            val next = root.querySelector("[aria-label='Next page']") as HTMLElement
            next.dispatchEvent(mouse("mousedown", 200))
            window.dispatchEvent(mouse("mousemove", 150))
            window.dispatchEvent(mouse("mouseup", 150, isPressed = false))
            next.click()
            settle()
            assertEquals(150.0, page().scrollLeft)
            assertEquals("2 / 3", place())
            // The mouse isn't pressed anymore.
            window.dispatchEvent(mouse("mousemove", 100))
            assertEquals(150.0, page().scrollLeft)

            next.click()
            settle()
            assertEquals("3 / 3", place())
            assertEquals(1.0, zoom())
            root.all("[aria-label='Fit to width']").single().click()
            settle()
            assertFalse(wheel(-300.0))
            assertEquals(1.0, zoom())
            assertTrue(wheel(-30.0, hasCtrl = true))
            assertTrue(zoom() > 1.0)
        }

    /** The server of the tests answers with a short page, which is completely visible. */
    private fun renderEpub() {
        val chapters = List(3) { BookChapter("${window.location.origin}/content/token/epub/chapter $it.xhtml") }
        val opened = OpenBookResponse(book, file(BookFormat.EPUB), "/missing", chapters = chapters)
        var style by mutableStateOf(ReaderStyle())
        render {
            BookReaderScreen(
                BookReaderScreenModel.Loaded(opened, ReadingPosition(0), positions::add, style = style, onStyleChange = { style = it }),
            )
        }
    }

    @Test
    fun chaptersCantRunScripts() =
        runTest {
            renderEpub()
            waitUntil { positions.isNotEmpty() }
            val frame = root.querySelector("iframe") as HTMLIFrameElement
            assertEquals("allow-same-origin", frame.getAttribute("sandbox"))
            val style = frame.contentDocument!!.getElementById("anystream-reader")
            assertTrue("font-size: 100%" in style!!.textContent.orEmpty())
        }

    @Test
    fun theNextChapterIsRemembered() =
        runTest {
            renderEpub()
            root.all("[aria-label='Next chapter']").single().click()
            waitUntil { positions.lastOrNull()?.position == 1 }
            assertEquals(1, positions.last().position)
            assertEquals("Chapter 2 of 3", place())

            root.all("[aria-label='Text size and colors']").single().click()
            waitUntil { root.all(".as-reader-text").isNotEmpty() }
            root.all("[aria-label='Larger text']").single().click()
            waitUntil { "110%" in root.querySelector(".as-reader-size")?.textContent.orEmpty() }
            assertEquals("110%", root.querySelector(".as-reader-size")?.textContent)
            press("Escape")
            assertTrue(root.all(".as-reader-text").isEmpty())
        }

    @Test
    fun theKeysAlsoWorkInTheTextOfAChapter() =
        runTest {
            renderEpub()
            waitUntil { positions.isNotEmpty() }
            press("ArrowRight")
            waitUntil { positions.last().position == 1 }
            val text = (root.querySelector("iframe") as HTMLIFrameElement).contentDocument!!
            text.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "ArrowRight", repeat = true)))
            text.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = " ", shiftKey = true)))
            waitUntil { positions.last().position == 0 }
            assertEquals("Chapter 1 of 3", place())
        }

    @Test
    fun aBookWithoutAnAuthorShowsItsSeriesInstead() =
        runTest {
            render { BookCard(book.copy(author = null), rememberContextMenuState()) }
            settle()
            assertEquals(listOf<String?>("Saga & Co, 2"), root.all(".as-poster-subtitle").map { it.textContent })
        }

    @Test
    fun aBookOffersWhatFitsToItsProgress() =
        runTest {
            val changes = mutableListOf<Boolean>()
            val finished = book.copy(progress = ReadingProgress(isFinished = true))
            val content = BookResponse(
                book = finished,
                files = listOf(file(BookFormat.PDF)),
                libraryId = LibraryId("books"),
                aboutAuthors = listOf(BookAuthor(TagId("a"), "Ann Writer", "She writes.")),
                detailsUrl = "https://openlibrary.org/works/OL1W",
            )
            render { BookScreen(BookScreenModel(MusicState.Loaded(content), onFinishedChange = changes::add)) }
            settle()
            val links = root.all("a").associate { it.textContent.orEmpty().trim() to it.getAttribute("href") }
            assertEquals("/read/a", links["Read again"])
            assertEquals("/library/books?series=Saga+%26+Co", links["Saga & Co, 2"])
            assertEquals("https://openlibrary.org/works/OL1W", links["More on Open Library"])
            assertTrue("She writes." in root.textContent.orEmpty())
            root.all("button").single { it.getAttribute("aria-label") == "Mark as unread" }.click()
            assertEquals(listOf(false), changes)
        }
}
