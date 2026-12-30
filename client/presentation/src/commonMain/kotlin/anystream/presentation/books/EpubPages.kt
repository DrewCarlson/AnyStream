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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.api.OpenBookResponse
import anystream.models.api.ReaderStyle
import io.ktor.http.Url
import io.ktor.http.decodeURLPart
import io.ktor.http.encodeURLPathPart
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val POSITION_INTERVAL = 500.milliseconds
private val LAYOUT_INTERVAL = 100.milliseconds
private val LAYOUT_TIMEOUT = 2.seconds

/** The last lines are still there on the next page. */
private const val PAGE_SHARE = 0.9f

/** How much of the visible text [EpubPages.scroll] moves. */
private const val SCROLL_SHARE = 0.4f

/** The sizes of a view are rounded. */
private const val EDGE_SHARE = 0.01f
private val OUTSIDE_SCHEMES = setOf("http", "https", "mailto")

/** The web view of an app. Nothing in it runs scripts, so only its sizes, in any unit, tell the position. */
interface EpubView {
    /** 0 until something is shown. */
    val fullHeight: Int
    val visibleHeight: Int
    var scrollOffset: Int

    /** How high a line of the text is. */
    val lineHeight: Int get() = 0

    /** Like a change of [scrollOffset], but it can be seen. */
    fun slideTo(offset: Int)

    fun load(url: String)
}

/** What an app shows of an EPUB. The style is a part of the addresses, the server adds it to the chapters. */
@Stable
class EpubPages(
    opened: OpenBookResponse,
    start: ReadingPosition,
    style: ReaderStyle = ReaderStyle(),
    /** Gets the address of a link that leads out of the book. */
    private val onOpenLink: (String) -> Unit = {},
) {
    private class Place(
        /** In the book, encoded. */
        val path: String,
        val part: Float = 0f,
        val anchor: String? = null,
    )

    private class Request(
        val place: Place,
        val url: String,
        val isSamePage: Boolean,
    ) {
        val loaded = CompletableDeferred<Unit>().apply { if (isSamePage) complete(Unit) }
    }

    private val root = opened.fileUrl.substringBeforeLast("/file/") + "/epub/"
    private val rootUrl = Url(root)
    private val paths = opened.chapters.map { it.url.removePrefix(root) }
    private val decodedPaths = paths.map { it.decoded() }
    private var place = Place(paths.getOrNull(start.position) ?: paths.firstOrNull().orEmpty(), start.part)
    private val returns = mutableStateListOf<Place>()
    private var view: EpubView? = null

    var style by mutableStateOf(style)
        private set

    /** The last one that was shown, also while something else of the book is. */
    var chapter by mutableIntStateOf(chapterOf(place.path) ?: 0)
        private set

    /** Null until a chapter was shown. */
    var position by mutableStateOf<ReadingPosition?>(null)
        private set
    var isShown by mutableStateOf(false)
        private set
    var hasFailed by mutableStateOf(false)
        private set

    /** Whether the server doesn't know the address any more, so the book has to be opened again. */
    var isGone = false
        private set

    /** Whether the user has followed a link. */
    val canReturn: Boolean get() = returns.isNotEmpty()
    private val requests = MutableStateFlow(Request(place, url(place), isSamePage = false))

    fun open(
        chapter: Int,
        anchor: String? = null,
    ) {
        open(Place(paths.getOrNull(chapter) ?: return, anchor = anchor))
    }

    private fun open(place: Place) {
        returns.clear()
        show(place)
    }

    /** Moves by what is visible, and on to the next or previous chapter at the end of one. */
    fun turn(isForward: Boolean) {
        val view = view?.takeIf { isShown && it.fullHeight > 0 && it.visibleHeight > 0 } ?: return
        val end = (view.fullHeight - view.visibleHeight).coerceAtLeast(0)
        val edge = (view.visibleHeight * EDGE_SHARE).roundToInt()
        val isAtEdge = if (isForward) view.scrollOffset >= end - edge else view.scrollOffset <= edge
        if (!isAtEdge) {
            // A line that was cut off at the end of this page is complete on the next one.
            val step = (view.visibleHeight * PAGE_SHARE).roundToInt().coerceAtMost(view.visibleHeight - view.lineHeight).coerceAtLeast(1)
            return view.slideTo((view.scrollOffset + if (isForward) step else -step).coerceIn(0, end))
        }
        turnChapter(isForward)
    }

    /**
     * A part of a page up or down, and from its end to the next chapter.
     *
     * @param isRepeated while a key is held, which stays in the chapter.
     */
    fun scroll(
        isForward: Boolean,
        isRepeated: Boolean = false,
    ) {
        val view = view?.takeIf { isShown && it.fullHeight > 0 && it.visibleHeight > 0 } ?: return
        val end = (view.fullHeight - view.visibleHeight).coerceAtLeast(0)
        val isAtEdge = if (isForward) view.scrollOffset >= end - 1 else view.scrollOffset <= 0
        if (!isAtEdge) {
            val step = (view.visibleHeight * SCROLL_SHARE).roundToInt().coerceAtLeast(1)
            view.slideTo((view.scrollOffset + if (isForward) step else -step).coerceIn(0, end))
        } else if (!isRepeated) {
            turnChapter(isForward)
        }
    }

    private fun turnChapter(isForward: Boolean) {
        // Notes can be pages of their own, which nothing follows.
        val current = chapterOf(place.path) ?: return
        val next = if (isForward) current + 1 else current - 1
        open(Place(paths.getOrNull(next) ?: return, part = if (isForward) 0f else 1f))
    }

    /** Goes back to where the last link was. */
    fun goBack() {
        if (canReturn) show(returns.removeAt(returns.lastIndex))
    }

    fun changeStyle(style: ReaderStyle) {
        if (style == this.style) return
        this.style = style
        reload()
    }

    fun reload() = show(place, isReload = true)

    /** Goes to a link that the view didn't open itself, but only if the user has pressed it. */
    fun follow(
        url: String,
        isPressed: Boolean,
    ) {
        if (!isPressed) return
        val link = findInBook(url)
        if (link != null) {
            returns += place
            val path = link.path()
            show(Place(chapterOf(path)?.let(paths::get) ?: path, anchor = link.fragment.ifEmpty { null }))
        } else if (url.substringBefore(':').lowercase() in OUTSIDE_SCHEMES) {
            onOpenLink(url)
        }
    }

    /** The view went to another part of the same page by itself. */
    fun onAnchor(url: String) {
        val anchor = findInBook(url)?.fragment.orEmpty()
        if (anchor.isEmpty() || !isShown || !isRequested(url) || anchor == requests.value.place.anchor) return
        returns += place
    }

    fun isInBook(url: String): Boolean = findInBook(url) != null

    /** False for a page that was replaced before it was loaded. */
    fun isRequested(url: String): Boolean {
        val link = findInBook(url) ?: return false
        return link.path().decoded() == place.path.decoded() && link.encodedQuery == style.query
    }

    fun onLoaded() {
        if (!hasFailed) requests.value.loaded.complete(Unit)
    }

    fun onFailed(isGone: Boolean = false) {
        if (hasFailed) return
        this.isGone = isGone
        hasFailed = true
        isShown = false
    }

    /** The system ends the process of a web view to get its memory. A page that has never been shown may be the reason itself. */
    fun onProcessGone() = if (isShown) reload() else onFailed()

    /** Shows what is asked for in [view] and follows its position, until it is cancelled. */
    suspend fun showIn(view: EpubView): Nothing {
        this.view = view
        requests.collectLatest { request ->
            if (hasFailed) return@collectLatest
            val anchor = request.place.anchor
            if (!request.isSamePage || anchor != null) view.load(request.url)
            request.loaded.await()
            if (anchor == null) view.scrollTo(request.place.part)
            isShown = true
            while (true) {
                delay(POSITION_INTERVAL)
                if (isShown) view.scrolledPart?.let(::onScrolled)
            }
        }
    }

    private fun onScrolled(part: Float) {
        place = Place(place.path, part)
        chapterOf(place.path)?.let { position = ReadingPosition(it, part) }
    }

    private fun show(
        target: Place,
        isReload: Boolean = false,
    ) {
        val isSamePage = !isReload && isShown && target.path == place.path
        place = target
        chapterOf(target.path)?.let { chapter = it }
        hasFailed = false
        if (!isSamePage) isShown = false
        requests.value = Request(target, url(target), isSamePage)
    }

    private fun url(place: Place): String {
        val anchor = place.anchor?.let { "#${it.encodeURLPathPart()}" }.orEmpty()
        return "$root${place.path}?${style.query}$anchor"
    }

    private fun chapterOf(path: String): Int? = decodedPaths.indexOf(path.decoded()).takeIf { it >= 0 }

    private fun findInBook(url: String): Url? =
        runCatching { Url(url) }.getOrNull()?.takeIf {
            it.user.isNullOrEmpty() &&
                it.protocol == rootUrl.protocol &&
                it.host.equals(rootUrl.host, ignoreCase = true) &&
                it.port == rootUrl.port &&
                it.encodedPath.startsWith(rootUrl.encodedPath)
        }

    private fun Url.path(): String = encodedPath.removePrefix(rootUrl.encodedPath)
}

/** From 0 to 1, null while it isn't known. A chapter that is completely visible is read. */
private val EpubView.scrolledPart: Float?
    get() {
        if (fullHeight <= 0 || visibleHeight <= 0) return null
        val hidden = fullHeight - visibleHeight
        return if (hidden <= 0) 1f else (scrollOffset.toFloat() / hidden).coerceIn(0f, 1f)
    }

private suspend fun EpubView.scrollTo(part: Float) {
    if (part > 0f) awaitLayout()
    scrollOffset = (part * (fullHeight - visibleHeight)).roundToInt().coerceAtLeast(0)
}

/** The text gets its height some time after it was loaded. */
private suspend fun EpubView.awaitLayout() {
    withTimeoutOrNull(LAYOUT_TIMEOUT) {
        var height = 0
        while (height == 0 || visibleHeight == 0 || height != fullHeight) {
            height = fullHeight
            delay(LAYOUT_INTERVAL)
        }
    }
}

/** The same address can be written in different ways. */
private fun String.decoded(): String = runCatching { decodeURLPart() }.getOrDefault(this)
