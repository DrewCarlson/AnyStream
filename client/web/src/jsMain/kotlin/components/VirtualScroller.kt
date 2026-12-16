/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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

import androidx.compose.runtime.*
import kotlinx.browser.document
import org.jetbrains.compose.web.ExperimentalComposeWebApi
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.AttrBuilderContext
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.HTMLDivElement
import web.dom.ElementId
import web.resize.ResizeObserver
import web.resize.ResizeObserverEntry
import kotlin.math.absoluteValue
import kotlin.math.ceil
import kotlin.random.Random

private const val DEFAULT_BUFFER_PAGES = 1

private enum class ScrollerDirection {
    Vertical,
    Horizontal,
}

private enum class ScrollerLayout {
    LINEAR,
    GRID,
}

@Composable
fun <T> VerticalGridScroller(
    items: List<T>,
    scrollbars: Boolean = true,
    bufferPages: Int = DEFAULT_BUFFER_PAGES,
    placeholderBody: (@Composable () -> Unit)? = null,
    attrs: AttrBuilderContext<HTMLDivElement>? = null,
    initialScrollTop: Int = 0,
    onScrolled: (top: Int) -> Unit = {},
    /** The indices of the rendered items, including those just outside of the visible part. */
    onRendered: (IntRange) -> Unit = {},
    /** The index of an item that is brought to the top, followed by [onJumped]. */
    jumpTarget: Int? = null,
    onJumped: () -> Unit = {},
    /** Above the items, scrolls with them. */
    header: (@Composable () -> Unit)? = null,
    itemBody: @Composable (T) -> Unit,
) {
    VirtualScroller(
        items = items,
        attrs = attrs,
        initialScrollTop = initialScrollTop,
        onScrolled = onScrolled,
        onRendered = onRendered,
        jumpTarget = jumpTarget,
        onJumped = onJumped,
        header = header,
        layout = ScrollerLayout.GRID,
        direction = ScrollerDirection.Vertical,
        scrollbars = scrollbars,
        bufferPages = bufferPages,
        placeholderBody = placeholderBody,
        itemBody = itemBody,
    )
}

@Composable
fun <T> HorizontalGridScroller(
    items: List<T>,
    scrollbars: Boolean = true,
    bufferPages: Int = DEFAULT_BUFFER_PAGES,
    placeholderBody: (@Composable () -> Unit)? = null,
    attrs: AttrBuilderContext<HTMLDivElement>? = null,
    itemBody: @Composable (T) -> Unit,
) {
    VirtualScroller(
        items = items,
        attrs = attrs,
        layout = ScrollerLayout.GRID,
        direction = ScrollerDirection.Horizontal,
        scrollbars = scrollbars,
        bufferPages = bufferPages,
        placeholderBody = placeholderBody,
        itemBody = itemBody,
    )
}

@Composable
fun <T> VerticalScroller(
    items: List<T>,
    scrollbars: Boolean = true,
    bufferPages: Int = DEFAULT_BUFFER_PAGES,
    placeholderBody: (@Composable () -> Unit)? = null,
    attrs: AttrBuilderContext<HTMLDivElement>? = null,
    itemBody: @Composable (T) -> Unit,
) {
    VirtualScroller(
        items = items,
        attrs = attrs,
        layout = ScrollerLayout.LINEAR,
        direction = ScrollerDirection.Vertical,
        scrollbars = scrollbars,
        bufferPages = bufferPages,
        placeholderBody = placeholderBody,
        itemBody = itemBody,
    )
}

@Composable
fun <T> HorizontalScroller(
    items: List<T>,
    scrollbars: Boolean = true,
    bufferPages: Int = DEFAULT_BUFFER_PAGES,
    placeholderBody: (@Composable () -> Unit)? = null,
    attrs: AttrBuilderContext<HTMLDivElement>? = null,
    itemBody: @Composable (T) -> Unit,
) {
    VirtualScroller(
        items = items,
        attrs = attrs,
        layout = ScrollerLayout.LINEAR,
        direction = ScrollerDirection.Horizontal,
        scrollbars = scrollbars,
        bufferPages = bufferPages,
        placeholderBody = placeholderBody,
        itemBody = itemBody,
    )
}

@Stable
private class VirtualScrollerState(
    private val layout: ScrollerLayout,
    private val direction: ScrollerDirection,
    private val bufferPages: Int,
) {
    private val instanceId = Random.nextLong().absoluteValue
    val parentId = "vs-parent-$instanceId"
    val placeHolderId = "vs-placeholder-$instanceId"
    val headerId = "vs-header-$instanceId"
    var headerHeight by mutableStateOf(0)
    var itemSizeWH by mutableStateOf(0 to 0)
    var viewportWH by mutableStateOf(0 to 0)
    var scrollOffsetXY by mutableStateOf(0 to 0)

    /** The number of items in a row, or in a column when scrolling horizontally. */
    private val itemsPerLine: Int
        get() = when {
            itemSizeWH.first == 0 || itemSizeWH.second == 0 -> 0
            layout == ScrollerLayout.LINEAR -> 1
            direction == ScrollerDirection.Vertical -> viewportWH.first / itemSizeWH.first
            else -> viewportWH.second / itemSizeWH.second
        }

    /** The space that is left in a row is spread between the items. */
    private val columnWidth: Int
        get() = if (layout == ScrollerLayout.GRID && itemsPerLine > 0) viewportWH.first / itemsPerLine else itemSizeWH.first

    fun calculateContainerSize(itemCount: Int): Pair<Int, Int> {
        val (itemWidth, itemHeight) = itemSizeWH
        val lines = if (itemsPerLine == 0) 0 else ceil(itemCount / itemsPerLine.toFloat()).toInt()
        return when (direction) {
            ScrollerDirection.Vertical -> itemsPerLine * columnWidth to lines * itemHeight
            ScrollerDirection.Horizontal -> lines * itemWidth to itemsPerLine * itemHeight
        }
    }

    /** The indices of the items to render for the current scroll offset. */
    fun getRenderedRange(itemCount: Int): IntRange {
        val (viewportSize, lineSize, offset) = when (direction) {
            ScrollerDirection.Vertical -> {
                Triple(viewportWH.second, itemSizeWH.second, (scrollOffsetXY.second - headerHeight).coerceAtLeast(0))
            }

            ScrollerDirection.Horizontal -> {
                Triple(viewportWH.first, itemSizeWH.first, scrollOffsetXY.first)
            }
        }
        if (itemsPerLine == 0 || viewportSize == 0) return IntRange.EMPTY
        val buffer = when (layout) {
            ScrollerLayout.GRID -> bufferPages
            ScrollerLayout.LINEAR -> bufferPages * viewportSize / lineSize
        }
        val firstLine = (offset / lineSize - buffer).coerceAtLeast(0)
        val lastLine = (offset + viewportSize) / lineSize + buffer
        return firstLine * itemsPerLine..((lastLine + 1) * itemsPerLine - 1).coerceAtMost(itemCount - 1)
    }

    fun getItemPosition(index: Int): Pair<Int, Int> {
        val (itemWidth, itemHeight) = itemSizeWH
        val line = index / itemsPerLine
        val indexInLine = index % itemsPerLine
        return when (direction) {
            ScrollerDirection.Vertical -> indexInLine * columnWidth to line * itemHeight
            ScrollerDirection.Horizontal -> line * itemWidth to indexInLine * itemHeight
        }
    }
}

@OptIn(ExperimentalComposeWebApi::class)
@Composable
private fun <T> VirtualScroller(
    items: List<T>,
    scrollbars: Boolean = true,
    bufferPages: Int = DEFAULT_BUFFER_PAGES,
    direction: ScrollerDirection = ScrollerDirection.Vertical,
    layout: ScrollerLayout = ScrollerLayout.GRID,
    attrs: AttrBuilderContext<HTMLDivElement>? = null,
    initialScrollTop: Int = 0,
    onScrolled: (top: Int) -> Unit = {},
    onRendered: (IntRange) -> Unit = {},
    jumpTarget: Int? = null,
    onJumped: () -> Unit = {},
    header: (@Composable () -> Unit)? = null,
    placeholderBody: (@Composable () -> Unit)? = null,
    itemBody: @Composable (T) -> Unit,
) {
    val scroller = remember(layout, direction, bufferPages) {
        VirtualScrollerState(layout, direction, bufferPages)
    }

    Div(
        {
            id(scroller.parentId)
            attrs?.invoke(this)
            style {
                position(Position.Relative)
                when (direction) {
                    ScrollerDirection.Vertical -> {
                        overflowY("scroll")
                        overflowX("hidden")
                    }

                    ScrollerDirection.Horizontal -> {
                        overflowX("scroll")
                        overflowY("hidden")
                    }
                }
                if (!scrollbars) {
                    property("scrollbar-width", "none")
                }
            }
            onScroll { event ->
                val element = (event.target as HTMLDivElement)
                val top = element.scrollTop.toInt()
                scroller.scrollOffsetXY = element.scrollLeft.toInt() to top
                onScrolled(top)
            }
        },
    ) {
        ObserverResize(
            id = scroller.parentId,
            onDisposed = {
                scroller.viewportWH = 0 to 0
                scroller.scrollOffsetXY = 0 to 0
            },
        ) { entry ->
            scroller.viewportWH = entry.contentRect.width.toInt() to entry.contentRect.height.toInt()
        }
        // An invisible item to determine the size
        Div(
            {
                id(scroller.placeHolderId)
                attr("inert", "")
                attr("aria-hidden", "true")
                style {
                    position(Position.Absolute)
                    opacity(0)
                    property("z-index", -100)
                    property("pointer-events", "none")
                }
            },
        ) {
            if (placeholderBody == null) {
                val firstItem = remember(items) { items.firstOrNull() }
                firstItem?.also { item -> itemBody(item) }
            } else {
                placeholderBody()
            }
            ObserverResize(scroller.placeHolderId) { entry ->
                scroller.itemSizeWH = entry.contentRect.width.toInt() to entry.contentRect.height.toInt()
            }
        }
        if (header != null) {
            Div({ id(scroller.headerId) }) { header() }
            ObserverResize(scroller.headerId, onDisposed = { scroller.headerHeight = 0 }) { entry ->
                scroller.headerHeight = entry.contentRect.height.toInt()
            }
        }
        val renderedRange by remember(scroller, items.size) {
            derivedStateOf { scroller.getRenderedRange(items.size) }
        }
        Div(
            {
                style {
                    val (w, h) = scroller.calculateContainerSize(items.size)
                    width(w.px)
                    height(h.px)
                    position(Position.Relative)
                }
            },
        ) {
            // The order in the document has to match the order on the screen for the keyboard and screen readers.
            renderedRange.forEach { index ->
                val item = items[index]
                key(item) {
                    Div(
                        {
                            style {
                                val (left, top) = scroller.getItemPosition(index)
                                position(Position.Absolute)
                                transform { translate(left.px, top.px) }
                            }
                        },
                    ) { itemBody(item) }
                }
            }
        }
        val hasSize = scroller.calculateContainerSize(items.size).second > 0
        DisposableEffect(hasSize) {
            if (hasSize && initialScrollTop > 0) scopeElement.scrollTop = initialScrollTop.toDouble()
            onDispose { }
        }
        DisposableEffect(hasSize, jumpTarget) {
            if (hasSize && jumpTarget != null) {
                scopeElement.scrollTop = (scroller.headerHeight + scroller.getItemPosition(jumpTarget).second).toDouble()
                onJumped()
            }
            onDispose { }
        }
        LaunchedEffect(renderedRange) {
            if (!renderedRange.isEmpty()) onRendered(renderedRange)
        }
    }
}

@Composable
private fun ObserverResize(
    id: String,
    onDisposed: () -> Unit = {},
    callback: (ResizeObserverEntry) -> Unit,
) {
    DisposableEffect(id, onDisposed, callback) {
        val observer = ResizeObserver { entries, _ ->
            entries.forEach(callback)
        }
        val target = requireNotNull(web.dom.document.getElementById(ElementId(id)))
        observer.observe(target)
        onDispose {
            observer.unobserve(target)
            onDisposed()
        }
    }
}
