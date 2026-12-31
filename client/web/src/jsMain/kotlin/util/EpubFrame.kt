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
package anystream.util

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.api.ReaderStyle
import anystream.presentation.books.ReadingPosition
import anystream.presentation.books.SidePages
import io.ktor.http.decodeURLPart
import kotlinx.browser.window
import org.w3c.dom.Document
import org.w3c.dom.Element
import org.w3c.dom.HTMLIFrameElement
import org.w3c.dom.asList
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.WheelEvent
import org.w3c.dom.url.URL
import kotlin.js.json
import kotlin.math.abs

private const val XHTML = "http://www.w3.org/1999/xhtml"
private const val XLINK = "http://www.w3.org/1999/xlink"
private const val CHECK_EVENT = "anystream-check"

/** The last lines are still there on the next page. */
private const val PAGE_SHARE = 0.9
private const val STYLE_ID = "anystream-reader"
private const val TWO_PAGES_CSS = "\nhtml:not([dir=\"rtl\"]):not(:has(> body[dir=\"rtl\"])) { overflow: hidden !important; }"
private const val WHEEL_PAUSE_MS = 150

/** Shows the chapters at the addresses [urls] in a frame, which has the same origin but can't run scripts. */
@Stable
internal class EpubFrame(
    private val urls: List<String>,
    start: ReadingPosition,
) {
    private class Target(
        val part: Float,
        val anchor: String?,
    )

    var chapter by mutableStateOf(start.position.coerceIn(0, urls.lastIndex.coerceAtLeast(0)))
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** They are steps in the history of the browser, chapters that were opened otherwise aren't. */
    var hasFollowedLinks = false
        private set
    private val paths = urls.map { path(it) }

    /** Links may only lead to other parts of the book. */
    private val root = urls.firstOrNull()?.let { URL(it).href.substringBefore("/epub/") + "/epub/" }
    private var frame: HTMLIFrameElement? = null
    private var target: Target? = Target(start.part, null)
    private var style = ReaderStyle()

    /** Whether two pages are next to each other. */
    var isSideways = false
        private set

    /** What the last position belongs to. */
    private var sideWidth = 0
    private var part = 0f

    /** Where the text was moved to for [part], which can begin a bit before it. Null once it was read further. */
    private var restoredOffset: Double? = null
    private var lastWheel = 0.0

    // From others the browser would go on to the page that was asked for last.
    private var requested: String? = null
    private var isLoaded = false

    /** Called for what happens in the frame, where the events don't reach this page. */
    var onKey: (KeyboardEvent) -> Unit = {}
    var onSwipe: (isForward: Boolean) -> Unit = {}

    /** Some browsers never call listeners in a frame without scripts. */
    var hasEvents = true
        private set

    fun attach(element: HTMLIFrameElement) {
        frame = element
        element.onload = {
            onLoad()
            null
        }
        val url = urls.getOrNull(chapter) ?: return run { hasFailed = true }
        requested = URL(url).href
        element.src = url
    }

    fun detach() {
        frame?.onload = null
        frame = null
    }

    fun open(
        chapter: Int,
        anchor: String? = null,
        part: Float = 0f,
    ) {
        val url = urls.getOrNull(chapter) ?: return
        val location = frame?.contentWindow?.location ?: return
        target = Target(part, anchor)
        val document = document()
        if (isLoaded && document != null && chapterOf(document) == chapter) return scrollToTarget(document)
        isLoaded = false
        hasFailed = false
        this.chapter = chapter
        requested = URL(url).href
        location.replace(url)
    }

    /**
     * Moves by what is visible, and on to the next or previous chapter at the end of one.
     *
     * @param staysInChapter while a key is held.
     */
    fun turn(
        isForward: Boolean,
        staysInChapter: Boolean = false,
    ) {
        val document = document()?.takeIf { isLoaded } ?: return
        val element = document.scrollingElement ?: return
        if (isSideways) {
            val next = element.sidePages.next(element.scrollLeft, isForward)
            if (next != null) return element.moveTo(next)
        }
        val hidden = element.scrollHeight - element.clientHeight
        val isAtEdge = isSideways || if (isForward) element.scrollTop >= hidden - 2 else element.scrollTop <= 2
        when {
            !isAtEdge -> scrollBy(element.clientHeight * if (isForward) PAGE_SHARE else -PAGE_SHARE)
            staysInChapter -> Unit
            isForward -> open(chapter + 1)
            else -> open(chapter - 1, part = 1f)
        }
    }

    /** @param distance in pixels, downwards. */
    fun scrollBy(distance: Double) {
        val behavior = if (window.matchMedia("(prefers-reduced-motion: reduce)").matches) "auto" else "smooth"
        document()?.scrollingElement?.asDynamic()?.scrollBy(json("top" to distance, "behavior" to behavior))
    }

    fun setStyle(style: ReaderStyle) {
        if (style == this.style) return
        this.style = style
        val document = document()?.takeIf { isLoaded } ?: return
        // The window can have another size since then.
        updatePart(document)
        applyStyle(document)
        restorePart(document)
    }

    /** Null while there is none, also in parts of the book that aren't chapters. */
    fun findPosition(): ReadingPosition? {
        val document = document()?.takeIf { isLoaded && it.asDynamic().readyState == "complete" } ?: return null
        if (document.URL != requested) hasFollowedLinks = true
        updatePart(document)
        return chapterOf(document)?.let { ReadingPosition(it, part) }
    }

    private fun updatePart(document: Document) {
        val wasSideways = isSideways
        val previousWidth = sideWidth
        updateLayout(document)
        // The window has another size, and the text is somewhere else.
        if (isSideways != wasSideways || (isSideways && sideWidth != previousWidth)) return restorePart(document)
        align(document)
        if (offset(document) == restoredOffset) return
        restoredOffset = null
        part = scrolledPart(document)
    }

    private fun restorePart(document: Document) {
        scrollTo(document, part)
        restoredOffset = offset(document)
    }

    /** After the browser has followed a link. */
    private fun align(document: Document) {
        val element = document.scrollingElement?.takeIf { isSideways && it.clientWidth == sideWidth } ?: return
        element.sidePages.aligned(element.scrollLeft)?.let(element::moveTo)
    }

    private fun offset(document: Document): Double? = document.scrollingElement?.run { if (isSideways) scrollLeft else scrollTop }

    private fun onLoad() {
        // Also after the address has expired, or when something else is shown.
        val document = document() ?: return run { hasFailed = true }
        if (document.URL == "about:blank") return
        // Some browsers show nothing then, which would count as read.
        isLoaded = !document.isEmpty
        hasFailed = !isLoaded
        if (hasFailed) return
        chapterOf(document)?.let { chapter = it }
        applyStyle(document)
        removeOtherLinks(document)
        scrollToTarget(document)
        listen(document)
    }

    private fun listen(document: Document) {
        hasEvents = false
        document.addEventListener(CHECK_EVENT, { hasEvents = true })
        document.dispatchEvent(Event(CHECK_EVENT))
        // Events of the frame have other classes than those of this page.
        document.addEventListener("keydown", { onKey(it.unsafeCast<KeyboardEvent>()) })
        document.onSwipe { onSwipe(it) }
        document.addEventListener("scroll", { align(document) })
        document.addEventListener("wheel", { event ->
            val wheel = event.unsafeCast<WheelEvent>()
            val distance = if (abs(wheel.deltaX) > abs(wheel.deltaY)) wheel.deltaX else wheel.deltaY
            // One movement on a touchpad consists of many.
            if (isSideways && distance != 0.0) {
                if (window.performance.now() - lastWheel > WHEEL_PAUSE_MS) turn(isForward = distance > 0)
                lastWheel = window.performance.now()
            }
        })
    }

    /** Of another site it isn't available. */
    private fun document(): Document? = runCatching { frame?.contentDocument }.getOrNull()

    private fun chapterOf(document: Document): Int? = paths.indexOf(path(document.URL)).takeIf { it >= 0 }

    private fun scrollToTarget(document: Document) {
        val target = target
        this.target = null
        val anchor = if (target == null) URL(document.URL).hash.removePrefix("#").decoded() else target.anchor
        val element = anchor?.takeIf(String::isNotEmpty)?.let { document.getElementById(it) }
        when {
            element != null -> if (isSideways) {
                val root = document.scrollingElement ?: return
                root.moveTo(root.sidePages.containing(root.scrollLeft + element.getBoundingClientRect().left))
            } else {
                element.scrollIntoView()
            }

            target != null -> scrollTo(document, target.part)
        }
        restoredOffset = null
        part = scrolledPart(document)
    }

    private fun applyStyle(document: Document) {
        val element = document.getElementById(STYLE_ID) ?: document.createElementNS(XHTML, "style").also {
            it.id = STYLE_ID
            (document.head ?: document.documentElement)?.appendChild(it)
        }
        // Only the reader moves whole pages.
        element.textContent = style.css + if (style.hasTwoPages) TWO_PAGES_CSS else ""
        updateLayout(document)
    }

    private fun updateLayout(document: Document) {
        // Books can keep the text from being shown in columns.
        isSideways = style.hasTwoPages &&
            document.body?.let { window.getComputedStyle(it).getPropertyValue("column-count") } == "2"
        sideWidth = document.scrollingElement?.clientWidth ?: 0
    }

    /** From 0 to 1. A chapter that is completely visible is read. */
    private fun scrolledPart(document: Document): Float {
        val element = document.scrollingElement ?: return 1f
        val hidden = if (isSideways) element.scrollWidth - element.clientWidth else element.scrollHeight - element.clientHeight
        val offset = if (isSideways) element.scrollLeft else element.scrollTop
        return if (hidden <= 0) 1f else (offset / hidden).toFloat().coerceIn(0f, 1f)
    }

    private fun scrollTo(
        document: Document,
        part: Float,
    ) {
        val element = document.scrollingElement ?: return
        if (isSideways) {
            element.moveTo(element.sidePages.at(part))
        } else {
            element.scrollTop = part.toDouble() * (element.scrollHeight - element.clientHeight)
        }
    }

    private fun removeOtherLinks(document: Document) {
        document.querySelectorAll("a, area").asList().forEach { node ->
            // Its class is another one than that of this page, so it can't be checked.
            val link = node.unsafeCast<Element>()
            link.removeAttribute("target")
            val address = link.getAttribute("href") ?: link.getAttributeNS(XLINK, "href") ?: return@forEach
            val isInBook = runCatching { URL(address, document.URL).href.startsWith(root.orEmpty()) }.getOrDefault(false)
            if (!isInBook) {
                link.removeAttribute("href")
                link.removeAttributeNS(XLINK, "href")
            }
        }
    }
}

private val Document.isEmpty: Boolean
    get() = body?.run { childElementCount == 0 && textContent.isNullOrBlank() } ?: true

private val Element.sidePages: SidePages get() = SidePages(scrollWidth.toDouble(), clientWidth.toDouble())

/** Without an animation, also when the book asks for one. */
private fun Element.moveTo(left: Double) {
    asDynamic().scrollTo(json("left" to left, "top" to 0, "behavior" to "instant"))
}

/** Without the different ways to write the same address. */
private fun path(url: String): String = URL(url).pathname.decoded()

private fun String.decoded(): String = runCatching { decodeURLPart() }.getOrDefault(this)
