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

import androidx.compose.runtime.*
import anystream.components.IconButton
import anystream.components.RangeInput
import anystream.components.activity.BiIcon
import anystream.components.media.MediaPageError
import anystream.components.media.MediaPageLoading
import anystream.models.api.BookContentsEntry
import anystream.models.api.BookFormat
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import anystream.models.api.ReaderTheme
import anystream.presentation.books.BookReaderScreenModel
import anystream.presentation.books.PageSpreads
import anystream.presentation.books.ReadingPosition
import anystream.util.EpubFrame
import anystream.util.MouseZoom
import anystream.util.onMouseZoom
import anystream.util.onSwipe
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.jetbrains.compose.web.attributes.ATarget
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.target
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.Image
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import kotlin.math.ceil

private const val POSITION_INTERVAL_MS = 500L

/** For the arrow keys, in pixels. */
private const val LINE_DISTANCE = 80.0

/** Pages that are loaded before they are needed. */
private const val PDF_WIDTH_STEP = 200
private const val PRELOADED_PAGES = 3

@Composable
internal fun BookReaderScreen(model: BookReaderScreenModel) {
    when (model) {
        BookReaderScreenModel.Loading -> MediaPageLoading("Opening the book")
        is BookReaderScreenModel.LoadingFailed -> MediaPageError("Couldn't open this book", model.message, model.onRetry)
        is BookReaderScreenModel.Loaded -> key(model.opened) { BookReader(model) }
    }
}

@Composable
private fun BookReader(model: BookReaderScreenModel.Loaded) {
    // Everything else is hidden meanwhile, see _books.scss.
    Div({
        classes("as-reader")
        attr("role", "dialog")
        attr("aria-modal", "true")
        attr("aria-label", model.opened.book.title)
        tabIndex(-1)
        ref {
            it.focus()
            onDispose { }
        }
    }) {
        // The one of a PDF stays when it is shown in another way.
        var position by remember { mutableStateOf(model.start) }
        val reader = model.copy(
            start = position,
            onPositionChange = {
                position = it
                model.onPositionChange(it)
            },
        )
        val hasTwoPages = model.style.hasTwoPages && canShowTwoPages()
        when (model.opened.file.format) {
            BookFormat.EPUB -> EpubReader(reader, hasTwoPages)

            BookFormat.COMIC -> PageReader(reader, hasTwoPages)

            // The viewer of the browser can't be told to do it.
            BookFormat.PDF -> if (hasTwoPages && model.opened.hasPages) PageReader(reader, hasTwoPages) else PdfReader(reader)
        }
    }
}

private val OpenBookResponse.hasPages: Boolean get() = pageUrl != null && file.length > 1

/** Only where they aren't too small. */
@Composable
private fun canShowTwoPages(): Boolean {
    val query = remember { window.matchMedia("(min-width: 860px) and (orientation: landscape)") }
    var matches by remember { mutableStateOf(query.matches) }
    DisposableEffect(query) {
        val listener: (Event) -> Unit = { matches = query.matches }
        query.asDynamic().addEventListener("change", listener)
        onDispose { query.asDynamic().removeEventListener("change", listener) }
    }
    return matches
}

@Composable
private fun TwoPagesButton(model: BookReaderScreenModel.Loaded) {
    if (!canShowTwoPages()) return
    val style = model.style
    IconButton(
        icon = "bi-layout-split",
        label = "Two pages",
        isActive = style.hasTwoPages,
        tooltipPlacement = "bottom",
        attrs = { attr("aria-pressed", style.hasTwoPages.toString()) },
    ) { model.onStyleChange(style.copy(hasTwoPages = !style.hasTwoPages)) }
}

/** @param isInHistory whether one step back in the history leaves the book. */
@Composable
private fun closeBookAction(
    model: BookReaderScreenModel.Loaded,
    isInHistory: () -> Boolean = { true },
): () -> Unit {
    val router = Router.current
    return {
        if (isInHistory() && window.history.length > 1) {
            window.history.back()
        } else {
            router.navigate("/book/${model.opened.book.id}", replace = true)
        }
    }
}

@Composable
private fun ReaderBar(
    model: BookReaderScreenModel.Loaded,
    onClose: () -> Unit,
    controls: @Composable () -> Unit,
) {
    Header({ classes("as-reader-bar") }) {
        IconButton("bi-chevron-left", "Close book", tooltipPlacement = "bottom") { onClose() }
        H1 { Text(model.opened.book.title) }
        Div({ classes("as-reader-controls") }) { controls() }
    }
}

@Composable
private fun EpubReader(
    model: BookReaderScreenModel.Loaded,
    hasTwoPages: Boolean,
) {
    val opened = model.opened
    val frame = remember { EpubFrame(opened.chapters.map { it.url }, model.start) }
    val look = model.style
    var panel by remember { mutableStateOf<EpubPanel?>(null) }
    val currentModel by rememberUpdatedState(model)
    LaunchedEffect(frame) {
        // A document without scripts doesn't tell the page around it that it was scrolled, not in every browser.
        while (isActive) {
            delay(POSITION_INTERVAL_MS)
            frame.findPosition()?.let { currentModel.onPositionChange(it) }
        }
    }
    LaunchedEffect(look, hasTwoPages) { frame.setStyle(look.copy(hasTwoPages = hasTwoPages)) }
    val close = closeBookAction(model, isInHistory = { !frame.hasFollowedLinks })
    ReaderBar(model, close) {
        if (opened.contents.isNotEmpty()) PanelButton(EpubPanel.CONTENTS, panel) { panel = it }
        PanelButton(EpubPanel.TEXT, panel) { panel = it }
        TwoPagesButton(model)
    }
    val onKey = readerKeys { event ->
        // The browser scrolls the text itself while it has the focus.
        val isInText = event.view != window
        when (event.key) {
            "Escape" -> if (panel == null) close() else panel = null

            "ArrowRight" -> frame.turn(isForward = true, staysInChapter = event.repeat)

            "ArrowLeft" -> frame.turn(isForward = false, staysInChapter = event.repeat)

            "PageDown" -> frame.turn(isForward = true, staysInChapter = event.repeat)

            "PageUp" -> frame.turn(isForward = false, staysInChapter = event.repeat)

            " " -> frame.turn(isForward = !event.shiftKey, staysInChapter = event.repeat)

            "ArrowDown" -> if (frame.isSideways) {
                frame.turn(true, event.repeat)
            } else if (isInText) {
                return@readerKeys false
            } else {
                frame.scrollBy(LINE_DISTANCE)
            }

            "ArrowUp" -> if (frame.isSideways) {
                frame.turn(false, event.repeat)
            } else if (isInText) {
                return@readerKeys false
            } else {
                frame.scrollBy(-LINE_DISTANCE)
            }

            "Home" -> frame.open(frame.chapter)

            "End" -> frame.open(frame.chapter, part = 1f)

            "+", "=" -> if (look.canGrow) model.onStyleChange(look.resized(1))

            "-" -> if (look.canShrink) model.onStyleChange(look.resized(-1))

            else -> return@readerKeys false
        }
        true
    }
    DisposableEffect(frame) {
        frame.onKey = onKey
        frame.onSwipe = { frame.turn(isForward = it) }
        // Where the keys of a frame can't be heard, the reader gets the focus back.
        val listener: (Event) -> Unit = {
            window.setTimeout({
                val focused = document.activeElement
                if (!frame.hasEvents && focused?.classList?.contains("as-reader-frame") == true) {
                    (focused.closest(".as-reader") as? HTMLElement)?.focus()
                }
            }, 0)
        }
        window.addEventListener("blur", listener)
        onDispose { window.removeEventListener("blur", listener) }
    }
    Div({
        classes("as-reader-content")
        if (hasTwoPages) {
            classes("has-sides")
            style {
                property("background-color", look.theme.background)
                property("color", look.theme.text)
            }
        }
    }) {
        when (panel) {
            EpubPanel.CONTENTS -> Contents(opened.contents, frame.chapter) { entry ->
                frame.open(entry.chapter, anchor = entry.anchor)
                panel = null
            }

            EpubPanel.TEXT -> TextOptions(look, model.onStyleChange)

            null -> Unit
        }
        // Without scripts, and only this page can look into it.
        Iframe({
            classes("as-reader-frame")
            attr("sandbox", "allow-same-origin")
            attr("referrerpolicy", "no-referrer")
            ref { element ->
                frame.attach(element)
                onDispose { frame.detach() }
            }
        }) {
            val title = opened.chapters.getOrNull(frame.chapter)?.title ?: "Chapter ${frame.chapter + 1}"
            // Not in the attributes above: a change of them removes all others first, also the address of the page.
            DisposableEffect(title) {
                scopeElement.title = title
                onDispose { }
            }
        }
        if (hasTwoPages) {
            PageButton("left", "Previous page", isEnabled = true) { frame.turn(isForward = false) }
            PageButton("right", "Next page", isEnabled = true) { frame.turn(isForward = true) }
        }
        if (frame.hasFailed) ReaderError("Couldn't load this chapter") { window.location.reload() }
    }
    Footer({ classes("as-reader-bar") }) {
        IconButton("bi-chevron-left", "Previous chapter", isEnabled = frame.chapter > 0) { frame.open(frame.chapter - 1) }
        Span({
            classes("as-reader-place")
            attr("role", "status")
        }) { Text("Chapter ${frame.chapter + 1} of ${opened.chapters.size}") }
        IconButton("bi-chevron-right", "Next chapter", isEnabled = frame.chapter < opened.chapters.lastIndex) {
            frame.open(frame.chapter + 1)
        }
    }
}

/** What covers a part of the text. */
private enum class EpubPanel(
    val label: String,
    val icon: String,
) {
    CONTENTS("Contents", "bi-list-ul"),
    TEXT("Text size and colors", "bi-type"),
}

@Composable
private fun PanelButton(
    panel: EpubPanel,
    shown: EpubPanel?,
    onChange: (EpubPanel?) -> Unit,
) {
    val isShown = panel == shown
    IconButton(
        icon = panel.icon,
        label = panel.label,
        tooltipPlacement = "bottom",
        attrs = { attr("aria-expanded", isShown.toString()) },
    ) { onChange(panel.takeUnless { isShown }) }
}

@Composable
private fun Contents(
    entries: List<BookContentsEntry>,
    chapter: Int,
    onOpen: (BookContentsEntry) -> Unit,
) {
    Nav({
        classes("as-reader-contents")
        attr("aria-label", "Contents")
    }) {
        entries.forEach { entry ->
            Button({
                attr("type", "button")
                style { property("--level", entry.level.toString()) }
                if (entry.chapter == chapter) attr("aria-current", "true")
                onClick { onOpen(entry) }
            }) { Text(entry.title) }
        }
    }
}

@Composable
private fun TextOptions(
    look: ReaderStyle,
    onChange: (ReaderStyle) -> Unit,
) {
    Div({
        classes("as-reader-text")
        attr("role", "group")
        attr("aria-label", EpubPanel.TEXT.label)
    }) {
        Div({ classes("as-reader-size") }) {
            IconButton("bi-dash-lg", "Smaller text", isEnabled = look.canShrink) { onChange(look.resized(-1)) }
            Span({ attr("role", "status") }) { Text("${look.textSize}%") }
            IconButton("bi-plus-lg", "Larger text", isEnabled = look.canGrow) { onChange(look.resized(1)) }
        }
        Div({
            classes("as-reader-themes")
            attr("role", "group")
            attr("aria-label", "Colors")
        }) {
            ReaderTheme.entries.forEach { theme ->
                Button({
                    attr("type", "button")
                    attr("aria-pressed", (theme == look.theme).toString())
                    style {
                        property("background-color", theme.background)
                        property("color", theme.text)
                    }
                    onClick { onChange(look.copy(theme = theme)) }
                }) { Text(theme.label) }
            }
        }
    }
}

@Composable
private fun PageReader(
    model: BookReaderScreenModel.Loaded,
    hasTwoPages: Boolean,
) {
    val pageCount = model.opened.file.length
        .coerceAtLeast(1)
    val spreads = PageSpreads(pageCount, hasTwoPages)
    var position by remember { mutableStateOf(model.start.position.coerceIn(0, pageCount - 1)) }
    val spread = spreads.spreadOf(position)
    val isPdf = model.opened.file.format == BookFormat.PDF
    // The server draws them in this size.
    val pdfWidth = remember { (ceil(window.innerWidth / 2 * window.devicePixelRatio / PDF_WIDTH_STEP) * PDF_WIDTH_STEP).toInt() }
    var fitsWidth by remember { mutableStateOf(false) }
    val isRightToLeft = model.isRightToLeft

    fun show(newSpread: Int) {
        if (newSpread == spread || newSpread !in 0 until spreads.count) return
        position = spreads.positionOf(newSpread)
        model.onPositionChange(ReadingPosition(position))
    }
    LaunchedEffect(spreads) {
        // The last page can be next to the one where the user was.
        if (hasTwoPages && spread == spreads.count - 1) model.onPositionChange(ReadingPosition(pageCount - 1))
    }

    fun url(number: Int) = "${model.opened.pageUrl}$number" + if (isPdf) "?width=$pdfWidth" else ""
    val forward = if (isRightToLeft) -1 else 1
    val close = closeBookAction(model)
    readerKeys { event ->
        when (event.key) {
            "Escape" -> close()
            "ArrowRight" -> show(spread + forward)
            "ArrowLeft" -> show(spread - forward)
            "PageDown" -> show(spread + 1)
            " " -> show(if (event.shiftKey) spread - 1 else spread + 1)
            "PageUp" -> show(spread - 1)
            "Home" -> show(0)
            "End" -> show(spreads.count - 1)
            else -> return@readerKeys false
        }
        true
    }
    val preloaded = remember { mutableMapOf<Int, Image>() }
    LaunchedEffect(spread, spreads) {
        val shown = spreads.pagesOf(spread)
        val pages = (shown.first() - shown.size..shown.last() + PRELOADED_PAGES).filter { it in 0 until pageCount }
        preloaded.keys.retainAll(pages.toSet())
        (pages - preloaded.keys).forEach { number -> preloaded[number] = Image().apply { src = url(number) } }
    }
    ReaderBar(model, close) {
        IconButton(
            icon = if (fitsWidth) "bi-arrows-vertical" else "bi-arrows",
            label = if (fitsWidth) "Fit to page" else "Fit to width",
            tooltipPlacement = "bottom",
        ) { fitsWidth = !fitsWidth }
        IconButton(
            icon = if (isRightToLeft) "bi-arrow-right" else "bi-arrow-left",
            label = if (isRightToLeft) "Read left to right" else "Read right to left",
            tooltipPlacement = "bottom",
        ) { model.onRightToLeftChange(!isRightToLeft) }
        if (pageCount > 1) TwoPagesButton(model)
    }
    val pages = spreads.pagesOf(spread)
    val zoom = remember(pages, fitsWidth) { MouseZoom() }
    val currentZoom by rememberUpdatedState(zoom)
    val currentTurn by rememberUpdatedState { isToTheLeft: Boolean ->
        // A finger moves the enlarged page.
        if (!zoom.isZoomed) show(if (isToTheLeft) spread + forward else spread - forward)
    }
    Div({
        classes("as-reader-content")
        ref {
            it.onSwipe { isToTheLeft -> currentTurn(isToTheLeft) }
            val stopZoom = it.onMouseZoom(scrolls = { fitsWidth }) { currentZoom }
            onDispose { stopZoom() }
        }
    }) {
        // Another element for every page, so it starts at the top.
        key(zoom) {
            PageSheet(zoom, fitsWidth) {
                Div({
                    classes("as-reader-sheet")
                    if (hasTwoPages) attr("dir", if (isRightToLeft) "rtl" else "ltr")
                }) { pages.forEach { PagePicture(url(it), it, isInPair = pages.size > 1) } }
            }
        }
        val left = if (isRightToLeft) spread + 1 else spread - 1
        PageButton("left", if (isRightToLeft) "Next page" else "Previous page", left in 0 until spreads.count) { show(left) }
        val right = if (isRightToLeft) spread - 1 else spread + 1
        PageButton("right", if (isRightToLeft) "Previous page" else "Next page", right in 0 until spreads.count) { show(right) }
    }
    Footer({ classes("as-reader-bar") }) {
        RangeInput(valueText = spreads.label(spread)) {
            classes("as-reader-slider")
            attr("aria-label", "Page")
            attr("dir", if (isRightToLeft) "rtl" else "ltr")
            attr("min", "1")
            attr("max", spreads.count.toString())
            value(spread + 1)
            onInput { event -> event.value?.toInt()?.let { show(it - 1) } }
        }
        Span({ classes("as-reader-place") }) { Text("${spreads.pagesOf(spread).joinToString("–") { "${it + 1}" }} / $pageCount") }
    }
}

@Composable
private fun PageSheet(
    zoom: MouseZoom,
    fitsWidth: Boolean,
    content: @Composable () -> Unit,
) {
    val scale = zoom.scale
    Div({
        classes("as-reader-page")
        if (fitsWidth) classes("fits-width")
        if (scale > 1) classes("is-zoomed")
        style { property("--zoom", scale.toString()) }
        ref {
            zoom.area = it
            onDispose { zoom.area = null }
        }
    }) { content() }
    SideEffect { zoom.onResized() }
}

@Composable
private fun PagePicture(
    url: String,
    page: Int,
    isInPair: Boolean,
) {
    var attempt by remember { mutableStateOf(0) }
    var hasFailed by remember { mutableStateOf(false) }
    Div({
        classes("as-reader-picture")
        if (isInPair) classes("in-pair")
    }) {
        if (hasFailed) {
            ReaderError("Couldn't load this page") {
                attempt++
                hasFailed = false
            }
        } else {
            Img(if (attempt == 0) url else "$url${if ('?' in url) "&" else "?"}attempt=$attempt", "Page ${page + 1}") {
                ref { element ->
                    element.onerror = { _, _, _, _, _ ->
                        hasFailed = true
                        null
                    }
                    onDispose { element.onerror = null }
                }
            }
        }
    }
}

@Composable
private fun PageButton(
    side: String,
    label: String,
    isEnabled: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-reader-turn", side)
        attr("type", "button")
        attr("aria-label", label)
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { BiIcon("bi-chevron-$side") }
}

/** The viewer of the browser doesn't tell which page it shows, so the user can note it. */
@Composable
private fun PdfReader(model: BookReaderScreenModel.Loaded) {
    val file = model.opened.file
    val url = model.opened.fileUrl
    val address = remember { "$url#page=${model.start.position + 1}" }
    val close = closeBookAction(model)
    readerKeys { event -> (event.key == "Escape").also { if (it) close() } }
    ReaderBar(model, close) {
        if (model.opened.hasPages) TwoPagesButton(model)
        Label(attrs = { classes("as-reader-place") }) {
            Text("I'm on page ")
            Input(InputType.Number) {
                classes("as-reader-number")
                attr("min", "1")
                if (file.length > 0) attr("max", file.length.toString())
                defaultValue(model.start.position + 1)
                onInput { event ->
                    val page = event.value?.toInt() ?: return@onInput
                    if (page >= 1 && (file.length == 0 || page <= file.length)) model.onPositionChange(ReadingPosition(page - 1))
                }
            }
            if (file.length > 0) Text(" of ${file.length}")
        }
        A(url, {
            classes("as-iconbtn")
            target(ATarget.Blank)
            attr("rel", "noopener noreferrer")
            attr("aria-label", "Open in a new tab")
            attr("title", "Open in a new tab")
        }) { BiIcon("bi-box-arrow-up-right") }
    }
    Div({ classes("as-reader-content") }) {
        // Browsers don't show a PDF in a sandbox. They run nothing that it contains in this page.
        Iframe({
            classes("as-reader-frame")
            attr("src", address)
            attr("title", model.opened.book.title)
        })
    }
}

@Composable
private fun ReaderError(
    message: String,
    onRetry: () -> Unit,
) {
    Div({
        classes("as-reader-error")
        attr("role", "alert")
    }) {
        BiIcon("bi-exclamation-circle")
        P { Text(message) }
        Button({
            classes("as-btn-secondary")
            attr("type", "button")
            onClick { onRetry() }
        }) { Text("Try again") }
    }
}

/**
 * @param onKey returns whether it used the key.
 * @return handles the keys of other documents.
 */
@Composable
private fun readerKeys(onKey: (event: KeyboardEvent) -> Boolean): (KeyboardEvent) -> Unit {
    val currentOnKey by rememberUpdatedState(onKey)
    val handle = remember {
        handle@{ event: KeyboardEvent ->
            if (event.defaultPrevented || event.ctrlKey || event.altKey || event.metaKey) return@handle
            // The others select text.
            if (event.shiftKey && event.key.length > 1) return@handle
            val control = (event.target as? Element)?.tagName?.lowercase()
            if (event.key != "Escape" && (control == "input" || (control == "button" && event.key == " "))) return@handle
            if (currentOnKey(event)) event.preventDefault()
        }
    }
    DisposableEffect(Unit) {
        val listener: (Event) -> Unit = { handle(it as KeyboardEvent) }
        document.addEventListener("keydown", listener)
        onDispose { document.removeEventListener("keydown", listener) }
    }
    return handle
}
