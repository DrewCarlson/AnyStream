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
package anystream.ui.books

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookChapter
import anystream.models.api.BookContentsEntry
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.models.api.BookResponse
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReadingProgress
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.BookScreenModel
import anystream.presentation.books.EpubPages
import anystream.presentation.books.EpubView
import anystream.presentation.books.ReadingPosition
import anystream.presentation.music.MusicState
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.plusOrMinus
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import java.awt.Color
import java.awt.image.BufferedImage
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.absolutePathString
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private const val URL = "https://test.local/api/books/content/t"
private val padding = PaddingValues(vertical = 24.dp)

/** Chapters that are four screens long. */
private class FakeView(
    private val pages: EpubPages,
) : EpubView {
    override val fullHeight = 2_000
    override val visibleHeight = 500
    override var scrollOffset = 0

    override fun slideTo(offset: Int) {
        scrollOffset = offset
    }

    override fun load(url: String) = if (failure) pages.onFailed() else pages.onLoaded()

    var failure = false
}

private fun epub(contents: Boolean = true) =
    OpenBookResponse(
        book = Book(MetadataId("book"), "The Book"),
        file = BookFile(MediaLinkId("epub"), BookFormat.EPUB, "book.epub", length = 3),
        fileUrl = "$URL/file/book.epub",
        chapters = (1..3).map { BookChapter("$URL/epub/$it.xhtml") },
        contents = if (contents) {
            listOf("One", "Two", "Three").mapIndexed {
                index,
                title,
                ->
                BookContentsEntry(title, index)
            }
        } else {
            emptyList()
        },
    )

private class EpubScreen(
    opened: OpenBookResponse = epub(),
    isTelevision: Boolean = true,
) : AutoCloseable {
    var model by mutableStateOf(BookReaderScreenModel.Loaded(opened, ReadingPosition(0)))
    var backs = 0
    lateinit var view: FakeView
    private val content: EpubContent = { pages, modifier ->
        view = remember { FakeView(pages) }
        LaunchedEffect(pages) { pages.showIn(view) }
        Box(modifier)
    }
    val screen = ScreenFixture(isTelevision = isTelevision, hasTabs = false) {
        BookReaderScreen(model, { backs++ }, contentPadding = padding, epubContent = content, hasOtherReaders = false)
    }

    init {
        screen.advance(1.seconds)
    }

    val place: String?
        get() = screen.nodes
            .firstOrNull { node -> with(screen) { node.name } == "The Book" && SemanticsProperties.StateDescription in node.config }
            ?.config
            ?.getOrNull(SemanticsProperties.StateDescription)

    override fun close() = screen.close()
}

/** What is only noticed from the sofa. */
class BookReaderRemoteTest :
    FunSpec({
        test("an EPUB is read with the arrow keys, from one chapter to the next") {
            EpubScreen().use { epub ->
                val screen = epub.screen
                screen.focused shouldBe "The Book"
                screen.names shouldNotContain "Contents"
                screen.press(Key.DirectionRight)
                epub.view.scrollOffset shouldBe 450
                screen.press(Key.DirectionLeft)
                epub.view.scrollOffset shouldBe 0
                listOf(Key.PageDown, Key.ChannelDown, Key.DirectionRight).forEach(screen::press)
                epub.view.scrollOffset shouldBe 1_350
                screen.press(Key.DirectionRight, times = 2)
                screen.advance(1.seconds)
                epub.place.orEmpty() shouldContain "Chapter 2 of 3 · 33%"
                screen.press(Key.DirectionLeft)
                screen.advance(1.seconds)
                epub.place.orEmpty() shouldContain "Chapter 1 of 3"
                epub.view.scrollOffset shouldBe 1_500
                screen.focused shouldBe "The Book"
            }
        }

        test("Up and Down scroll the text, and go on to the next chapter at its end") {
            EpubScreen().use { epub ->
                val screen = epub.screen
                screen.press(Key.DirectionDown)
                epub.view.scrollOffset shouldBe 200
                screen.press(Key.DirectionUp)
                epub.view.scrollOffset shouldBe 0
                // The first page has nothing before it.
                screen.press(Key.DirectionUp)
                epub.place.orEmpty() shouldContain "Chapter 1 of 3"
                screen.press(Key.DirectionDown, times = 8)
                epub.view.scrollOffset shouldBe 1_500
                epub.place.orEmpty() shouldContain "Chapter 1 of 3"
                screen.press(Key.DirectionDown)
                screen.advance(1.seconds)
                epub.place.orEmpty() shouldContain "Chapter 2 of 3"
                epub.view.scrollOffset shouldBe 0
                screen.names shouldNotContain "Contents"
                screen.focused shouldBe "The Book"
            }
        }

        test("a key that is held turns one page") {
            EpubScreen().use { epub ->
                epub.screen.press(Key.DirectionRight, holdFor = 1.seconds)
                epub.view.scrollOffset shouldBe 450
                epub.screen.press(Key.DirectionRight)
                epub.view.scrollOffset shouldBe 900
            }
        }

        test("OK shows the controls, which Back hides again") {
            EpubScreen().use { epub ->
                val screen = epub.screen
                listOf(Key.DirectionCenter, Key.Enter).forEach { key ->
                    screen.press(key, holdFor = 1.seconds)
                    screen.focused shouldBe "Contents"
                    // Nothing was pressed by the same key.
                    screen.names shouldNotContain "Two"
                    screen.press(Key.DirectionRight)
                    screen.focused shouldBe "Text and colors"
                    epub.view.scrollOffset shouldBe 0
                    screen.press(Key.DirectionDown)
                    screen.press(Key.DirectionDown)
                    listOf("Previous chapter", "Next chapter") shouldContain screen.focused
                    screen.press(Key.DirectionUp)
                    screen.goBack()
                    screen.names shouldNotContain "Contents"
                    screen.focused shouldBe "The Book"
                }
                epub.backs shouldBe 0
                screen.names shouldNotContain "More"
            }
        }

        test("the contents lead to a chapter, and the text is there again") {
            EpubScreen().use { epub ->
                val screen = epub.screen
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "One"
                screen.moveTo("Three", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                epub.place.orEmpty() shouldContain "Chapter 3 of 3"
                screen.names shouldNotContain "Contents"
                screen.focused shouldBe "The Book"
                screen.press(Key.DirectionRight)
                epub.view.scrollOffset shouldBe 450
            }
        }

        test("the size of the text is changed with the remote") {
            EpubScreen(epub(contents = false)).use { epub ->
                val screen = epub.screen
                val sizes = mutableListOf<Int>()
                epub.model = epub.model.copy(
                    style = ReaderStyle.Television,
                    onStyleChange = {
                        sizes += it.textSize
                        epub.model = epub.model.copy(style = it)
                    },
                )
                screen.advance(1.seconds)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Text and colors"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Larger text"
                screen.press(Key.DirectionCenter, times = 2)
                sizes shouldBe listOf(160, 170)
                screen.names shouldContain "170%"
                screen.goBack()
                screen.focused shouldBe "Text and colors"
                screen.goBack()
                screen.focused shouldBe "The Book"
            }
        }

        test("a chapter that failed can be loaded again or left") {
            EpubScreen().use { epub ->
                val screen = epub.screen
                epub.view.failure = true
                screen.press(Key.DirectionCenter)
                screen.moveTo("Next chapter", Key.DirectionDown).let { screen.press(Key.DirectionCenter) }
                screen.goBack()
                screen.focused shouldBe "Try again"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Contents"
                screen.goBack()
                screen.focused shouldBe "Try again"
                epub.view.failure = false
                screen.press(Key.DirectionCenter)
                screen.advance(1.seconds)
                screen.focused shouldBe "The Book"
                screen.press(Key.DirectionRight)
                epub.view.scrollOffset shouldBe 450
            }
        }

        test("the keys are explained until one was pressed") {
            EpubScreen().use { epub ->
                val screen = epub.screen
                val hint = "Scroll with Up and Down, or turn pages with Left and Right. Press OK for the contents and text size."
                screen.names shouldNotContain hint
                epub.model = epub.model.copy(showsKeys = true, onKeysSeen = { epub.model = epub.model.copy(showsKeys = false) })
                screen.advance(100.milliseconds)
                screen.names shouldContain hint
                screen.press(Key.DirectionRight)
                screen.names shouldNotContain hint
                epub.view.scrollOffset shouldBe 450
            }
        }

        test("the controls stay visible on phones") {
            EpubScreen(isTelevision = false).use { epub ->
                epub.screen.names shouldContain "Contents"
                epub.screen.names shouldContain "Next chapter"
                epub.screen.names shouldContain "Chapter 1 of 3"
            }
        }

        /** Portrait pages, of which only those in [exist] can be loaded. */
        fun pdf(exist: Set<Int>): Pair<OpenBookResponse, (Int) -> Unit> {
            val folder = Files.createTempDirectory("pages").resolve("page").createDirectories()

            fun write(page: Int) {
                val picture = BufferedImage(300, 400, BufferedImage.TYPE_INT_RGB)
                picture.createGraphics().run {
                    color = Color.WHITE
                    fillRect(0, 0, 300, 400)
                }
                ImageIO.write(picture, "png", folder.resolve("$page").toFile())
            }
            exist.forEach(::write)
            // A comic, because its addresses have no width.
            val file = BookFile(MediaLinkId("file"), BookFormat.COMIC, "a.cbz", length = 4, hasPages = true)
            val url = "file://${folder.absolutePathString()}/"
            return OpenBookResponse(Book(MetadataId("book"), "The Book"), file, "file:///missing", pageUrl = url) to ::write
        }

        fun ScreenFixture.page() = node("The Book").config.getOrNull(SemanticsProperties.StateDescription)

        /** Also of what is outside of the screen. */
        fun ScreenFixture.shownWidth(name: String) =
            node(name).layoutInfo.coordinates.run { localToRoot(Offset(size.width.toFloat(), 0f)).x - localToRoot(Offset.Zero).x }

        test("pages as wide as the screen are read from top to bottom") {
            var model by mutableStateOf(BookReaderScreenModel.Loaded(pdf((0..3).toSet()).first, ReadingPosition(0)))
            ScreenFixture(hasTabs = false) {
                BookReaderScreen(model.copy(onFitsWidthChange = { model = model.copy(fitsWidth = it) }), {}, contentPadding = padding)
            }.use { screen ->
                screen.press(Key.DirectionRight)
                screen.page() shouldBe "Page 2 of 4"
                screen.press(Key.DirectionDown)
                screen.page() shouldBe "Page 3 of 4"
                screen.press(Key.DirectionUp, times = 2)
                screen.page() shouldBe "Page 1 of 4"
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionUp)
                screen.focused shouldBe "Fit to width"
                screen.press(Key.DirectionCenter)
                model.fitsWidth shouldBe true
                screen.goBack()
                screen.focused shouldBe "The Book"
                // 960 x 1280, of which 492 are visible.
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionDown)
                screen.page() shouldBe "Page 1 of 4"
                screen.press(Key.DirectionRight)
                screen.page() shouldBe "Page 2 of 4"
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionLeft)
                screen.page() shouldBe "Page 2 of 4"
                // Back at the end of the page before.
                screen.press(Key.DirectionLeft)
                screen.page() shouldBe "Page 1 of 4"
                screen.press(Key.DirectionRight)
                screen.page() shouldBe "Page 2 of 4"
            }
        }

        test("two pages are next to each other after the cover, and the place stays without them") {
            val positions = mutableListOf<Int>()
            var model by mutableStateOf(
                BookReaderScreenModel.Loaded(
                    pdf((0..3).toSet()).first,
                    ReadingPosition(0),
                    onPositionChange = { positions += it.position },
                ),
            )
            val window = object : WindowInfo {
                override val isWindowFocused = true
                override val containerSize = IntSize(960, 540)
            }
            ScreenFixture(hasTabs = false) {
                CompositionLocalProvider(LocalWindowInfo provides window) {
                    BookReaderScreen(model.copy(onStyleChange = { model = model.copy(style = it) }), {}, contentPadding = padding)
                }
            }.use { screen ->
                // Turning a page hides the controls.
                screen.press(Key.DirectionRight)
                screen.press(Key.DirectionLeft)
                screen.press(Key.DirectionCenter)
                screen.press(Key.DirectionUp)
                screen.moveTo("Read from right to left", Key.DirectionRight)
                screen.moveTo("Two pages", Key.DirectionLeft)
                screen.press(Key.DirectionCenter)
                model.style.hasTwoPages shouldBe true
                screen.goBack()
                screen.page() shouldBe "Page 1 of 4"
                screen.press(Key.DirectionRight)
                screen.page() shouldBe "Pages 2–3 of 4"
                listOf("Page 2", "Page 3").forEach { screen.names shouldContain it }
                model = model.copy(style = ReaderStyle())
                screen.advance(1.seconds)
                screen.page() shouldBe "Page 2 of 4"
                model = model.copy(style = ReaderStyle(hasTwoPages = true))
                screen.advance(1.seconds)
                screen.press(Key.DirectionRight)
                screen.page() shouldBe "Page 4 of 4"
                positions.last() shouldBe 3
            }
        }

        test("two fingers enlarge a page in any direction, and one moves it without turning it") {
            val model = BookReaderScreenModel.Loaded(pdf((0..3).toSet()).first, ReadingPosition(1))
            ScreenFixture(isTelevision = false, hasTabs = false) { BookReaderScreen(model, {}) }.use { screen ->
                val middle = Offset(480f, 270f)

                fun pinch(
                    from: Offset,
                    to: Offset,
                ) = screen.pinch(middle - from to middle + from, middle - to to middle + to)
                screen.advance(1.seconds)
                val normal = screen.shownWidth("Page 2")
                listOf(Offset(1f, 0f), Offset(0f, 1f), Offset(1f, 1f)).forEach { direction ->
                    pinch(direction * 50f, direction * 100f)
                    screen.page() shouldBe "Page 2 of 4"
                    screen.shownWidth("Page 2") shouldBe (normal * 2 plusOrMinus normal / 5)
                    screen.swipe(middle, middle - Offset(300f, 0f))
                    screen.page() shouldBe "Page 2 of 4"
                    pinch(direction * 100f, direction * 25f)
                    screen.shownWidth("Page 2") shouldBe normal
                }
                // The other finger comes later, or doesn't move.
                listOf(Offset(-40f, 0f), Offset(40f, 0f), Offset(0f, 40f)).forEach { alone ->
                    screen.pinch(middle to middle + Offset(50f, 0f), middle to middle + Offset(100f, 0f), alone)
                    screen.page() shouldBe "Page 2 of 4"
                    screen.shownWidth("Page 2") shouldBe (normal * 2 plusOrMinus normal / 5)
                    screen.pinch(middle to middle + Offset(100f, 0f), middle to middle + Offset(25f, 0f))
                    screen.shownWidth("Page 2") shouldBe normal
                }
                screen.page() shouldBe "Page 2 of 4"
                screen.swipe(middle, middle - Offset(400f, 0f), 200.milliseconds)
                screen.page() shouldBe "Page 3 of 4"
            }
        }

        test("a page that can't be loaded doesn't stop the others") {
            val (opened, write) = pdf(setOf(0, 2, 3))
            var backs = 0
            ScreenFixture(hasTabs = false) {
                BookReaderScreen(
                    BookReaderScreenModel.Loaded(opened, ReadingPosition(0)),
                    { backs++ },
                    contentPadding = padding,
                    hasOtherReaders = true,
                )
            }.use { screen ->
                screen.press(Key.DirectionRight)
                screen.names shouldContain "Couldn't load page 2."
                screen.names shouldContain "Open in another app"
                screen.focused shouldBe "Try again"
                screen.press(Key.DirectionRight)
                screen.page() shouldBe "Page 3 of 4"
                screen.focused shouldBe "The Book"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Try again"
                write(1)
                screen.press(Key.DirectionCenter)
                screen.names shouldNotContain "Couldn't load page 2."
                screen.focused shouldBe "The Book"
                backs shouldBe 0
            }
        }

        fun details(
            vararg files: BookFile,
            progress: ReadingProgress? = null,
            showsEpub: Boolean = false,
            hasOtherReaders: Boolean = false,
            onRead: (MediaLinkId) -> Unit = {},
        ) = ScreenFixture {
            BookScreen(
                BookScreenModel(MusicState.Loaded(BookResponse(Book(MetadataId("book"), "Book", progress = progress), files.toList()))),
                { _, id -> onRead(id) },
                { _, _ -> },
                {},
                {},
                showsEpub = showsEpub,
                hasOtherReaders = hasOtherReaders,
            )
        }

        test("books that the TV can show are read from their page, others say why they can't") {
            val epub = epub().file
            val pdf = BookFile(MediaLinkId("pdf"), BookFormat.PDF, "a.pdf", length = 3, hasPages = true)
            val read = mutableListOf<MediaLinkId>()
            details(epub, showsEpub = true) { read += it }.use { it.press(Key.DirectionCenter) }
            details(pdf) { read += it }.use { screen ->
                screen.focused shouldBe "Read"
                screen.names shouldNotContain "Open in another app"
                screen.press(Key.DirectionCenter)
            }
            read shouldBe listOf(epub.mediaLinkId, pdf.mediaLinkId)
            read.clear()
            // An older server doesn't draw the pages.
            val unreadable = listOf(epub to "This TV can't show EPUB books.", pdf.copy(hasPages = false) to "This TV can't show PDF books.")
            unreadable.forEach { (file, message) ->
                details(file).use { screen ->
                    screen.names shouldContain message
                    screen.names shouldNotContain "Read"
                    screen.names shouldNotContain "Open in another app"
                    screen.focused shouldBe "Mark as read"
                }
                details(file, hasOtherReaders = true).use { it.focused shouldBe "Open in another app" }
            }
            read.shouldBeEmpty()
        }

        test("a file that the TV can show is read when the first or last one can't be") {
            val epub = epub().file
            val pdf = BookFile(MediaLinkId("pdf"), BookFormat.PDF, "a.pdf", length = 3, hasPages = true)
            val read = mutableListOf<MediaLinkId>()
            // The place in the EPUB says nothing about the PDF.
            listOf(null, ReadingProgress(1, mediaLinkId = epub.mediaLinkId)).forEach { progress ->
                details(epub, pdf, progress = progress) { read += it }.use { screen ->
                    screen.focused shouldBe "Read"
                    screen.press(Key.DirectionCenter)
                }
            }
            read shouldBe listOf(pdf.mediaLinkId, pdf.mediaLinkId)
            details(epub, pdf, progress = ReadingProgress(1, mediaLinkId = pdf.mediaLinkId)).use { it.focused shouldBe "Continue" }
            details(epub, pdf.copy(hasPages = false)).use { screen ->
                screen.names shouldContain "This TV can't show EPUB books."
                screen.names shouldNotContain "Read"
            }
        }
    })
