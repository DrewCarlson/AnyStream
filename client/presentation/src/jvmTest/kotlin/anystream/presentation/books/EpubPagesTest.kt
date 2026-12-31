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
package anystream.presentation.books

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookChapter
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.seconds

private const val ROOT = "https://test.local/api/books/content/t/epub"
private const val STYLE = "?theme=DARK&size=100"

private val opened = OpenBookResponse(
    book = Book(MetadataId("a"), "A Book"),
    file = BookFile(MediaLinkId("file"), BookFormat.EPUB, "a.epub", length = 3),
    fileUrl = "https://test.local/api/books/content/t/file/a.epub",
    chapters = listOf("1%20a", "2", "3").map { BookChapter("$ROOT/text/$it.xhtml") },
)

private class FakeView : EpubView {
    val loaded = mutableListOf<String>()
    override var fullHeight = 0
    override val visibleHeight = 100
    override var scrollOffset = 0
    override var lineHeight = 0
    override var fullWidth = 100
    override var visibleWidth = 100
    override var sideOffset = 0
    override var isSideways = false

    override fun slideTo(offset: Int) {
        scrollOffset = offset
    }

    override fun load(url: String) {
        loaded += url
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
private fun TestScope.passTime() = advanceTimeBy(1.seconds)

private fun TestScope.show(
    pages: EpubPages,
    view: FakeView,
) {
    backgroundScope.launch { pages.showIn(view) }
    finishLoading(pages, view)
}

private fun TestScope.finishLoading(
    pages: EpubPages,
    view: FakeView,
    height: Int = 1_100,
) {
    passTime()
    view.fullHeight = height
    view.scrollOffset = 0
    pages.onLoaded()
    passTime()
}

class EpubPagesTest :
    FunSpec({
        test("pages are turned from one chapter to the next and back to its end") {
            runTest {
                val view = FakeView()
                val pages = EpubPages(opened, ReadingPosition(0, 0f))
                pages.turn(isForward = true)
                show(pages, view)
                pages.turn(isForward = false)
                pages.chapter shouldBe 0
                pages.turn(isForward = true)
                view.scrollOffset shouldBe 90
                view.scrollOffset = 960
                pages.turn(isForward = true)
                view.scrollOffset shouldBe 1_000
                pages.chapter shouldBe 0
                pages.turn(isForward = true)
                pages.chapter shouldBe 1
                finishLoading(pages, view)
                view.scrollOffset shouldBe 0
                pages.turn(isForward = false)
                pages.chapter shouldBe 0
                finishLoading(pages, view)
                view.scrollOffset shouldBe 1_000

                pages.open(2)
                finishLoading(pages, view, height = 80)
                pages.turn(isForward = true)
                pages.chapter shouldBe 2
                pages.isShown shouldBe true
            }
        }

        test("two pages next to each other are turned together, and the place stays when the device is turned") {
            runTest {
                val view = FakeView()
                val pages = EpubPages(opened, ReadingPosition(0), ReaderStyle(hasTwoPages = true))
                view.fullWidth = 250
                backgroundScope.launch { pages.showIn(view) }
                finishLoading(pages, view, height = 100)
                view.loaded.single() shouldBe "$ROOT/text/1%20a.xhtml$STYLE&columns=2"
                listOf(pages.isSideways, view.isSideways, pages.isShown) shouldBe listOf(true, true, true)
                pages.turn(isForward = true)
                view.sideOffset shouldBe 100
                passTime()
                pages.position shouldBe ReadingPosition(0, 100 / 150f)

                view.fullWidth = 100
                view.fullHeight = 700
                view.sideOffset = 0
                passTime()
                pages.isSideways shouldBe false
                view.scrollOffset shouldBe 400

                view.fullWidth = 250
                view.fullHeight = 100
                passTime()
                view.sideOffset shouldBe 100
                pages.scroll(isForward = true)
                view.sideOffset shouldBe 150
                pages.scroll(isForward = true, isRepeated = true)
                pages.chapter shouldBe 0
                pages.turn(isForward = true)
                pages.chapter shouldBe 1
            }
        }

        test("a server that doesn't know two pages doesn't let any text be skipped") {
            runTest {
                val view = FakeView().apply { fullWidth = 300 }
                val pages = EpubPages(opened, ReadingPosition(0), ReaderStyle(hasTwoPages = true))
                show(pages, view)
                passTime()
                pages.turn(isForward = true)
                listOf(view.sideOffset, view.scrollOffset) shouldBe listOf(0, 90)
            }
        }

        test("no line is skipped when large ones are cut off at the end of a page") {
            runTest {
                val view = FakeView().apply { lineHeight = 30 }
                val pages = EpubPages(opened, ReadingPosition(0))
                show(pages, view)
                pages.turn(isForward = true)
                view.scrollOffset shouldBe 70
                pages.turn(isForward = false)
                view.scrollOffset shouldBe 0
                ReaderStyle(textSize = 150).lineHeight shouldBe 38.4f
            }
        }

        test("a chapter continues where the user was") {
            runTest {
                val view = FakeView()
                val pages = EpubPages(opened, ReadingPosition(1, 0.5f))
                backgroundScope.launch { pages.showIn(view) }
                passTime()
                view.loaded shouldContainExactly listOf("$ROOT/text/2.xhtml$STYLE")
                pages.isShown shouldBe false
                pages.position.shouldBeNull()
                finishLoading(pages, view)
                pages.isShown shouldBe true
                view.scrollOffset shouldBe 500
                view.scrollOffset = 750
                passTime()
                pages.position shouldBe ReadingPosition(1, 0.75f)

                pages.open(2)
                pages.isShown shouldBe false
                finishLoading(pages, view, height = 80)
                pages.position shouldBe ReadingPosition(2, 1f)
                pages.open(3)
                pages.chapter shouldBe 2
            }
        }

        test("links lead through the book and back") {
            runTest {
                val view = FakeView()
                val pages = EpubPages(opened, ReadingPosition(0))
                show(pages, view)
                view.scrollOffset = 300
                passTime()
                // Another way to write the address of the first chapter.
                pages.follow("https://TEST.local:443/api/books/content/t/epub/text/1 a.xhtml#n%201", isPressed = true)
                passTime()
                view.loaded.last() shouldBe "$ROOT/text/1%20a.xhtml$STYLE#n%201"
                pages.isShown shouldBe true
                pages.canReturn shouldBe true

                pages.follow("$ROOT/notes.xhtml", isPressed = true)
                finishLoading(pages, view)
                view.loaded.last() shouldBe "$ROOT/notes.xhtml$STYLE"
                pages.chapter shouldBe 0
                pages.goBack()
                finishLoading(pages, view)
                pages.goBack()
                passTime()
                view.scrollOffset shouldBe 300
                pages.canReturn shouldBe false

                pages.onAnchor("$ROOT/text/1%20a.xhtml$STYLE#other")
                pages.canReturn shouldBe true
                pages.open(1)
                pages.canReturn shouldBe false
            }
        }

        test("only pressed links leave the book") {
            val links = mutableListOf<String>()
            val pages = EpubPages(opened, ReadingPosition(0), onOpenLink = links::add)
            val outside = listOf(
                "https://example.org/",
                "https://test.local/api/books/content/other/epub/1.xhtml",
                "https://test.local.example.org/api/books/content/t/epub/1.xhtml",
                "mailto:author@example.org",
            )
            outside.forEach { pages.follow(it, isPressed = false) }
            links.shouldBeEmpty()
            val blocked = listOf("file:///etc/hosts", "javascript:alert()", "intent://scan/#Intent;end", "content://media/1", "about:blank")
            (outside + blocked).forEach {
                pages.isInBook(it) shouldBe false
                pages.follow(it, isPressed = true)
            }
            links shouldContainExactly outside
            pages.canReturn shouldBe false
        }

        test("another style keeps the place") {
            runTest {
                val view = FakeView()
                val pages = EpubPages(opened, ReadingPosition(0, 0.2f))
                show(pages, view)
                pages.changeStyle(ReaderStyle(ReaderTheme.SEPIA, 200))
                pages.isRequested("$ROOT/text/1%20a.xhtml$STYLE") shouldBe false
                finishLoading(pages, view, height = 2_100)
                view.loaded.last() shouldBe "$ROOT/text/1%20a.xhtml?theme=SEPIA&size=200"
                view.scrollOffset shouldBe 400
            }
        }

        test("a chapter that failed can be loaded again") {
            runTest {
                val view = FakeView()
                val pages = EpubPages(opened, ReadingPosition(1, 0.5f))
                backgroundScope.launch { pages.showIn(view) }
                passTime()
                pages.onFailed(isGone = true)
                pages.onLoaded()
                passTime()
                pages.hasFailed shouldBe true
                pages.isGone shouldBe true
                pages.isShown shouldBe false
                pages.reload()
                finishLoading(pages, view)
                pages.hasFailed shouldBe false
                view.scrollOffset shouldBe 500

                pages.onProcessGone()
                pages.hasFailed shouldBe false
                pages.onProcessGone()
                pages.hasFailed shouldBe true
            }
        }
    })
