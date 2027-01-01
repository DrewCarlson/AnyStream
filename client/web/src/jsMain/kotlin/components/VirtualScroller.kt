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

@Stable
private class VirtualScrollerState(
    private val bufferPages: Int,
) {
    private val instanceId = Random.nextLong().absoluteValue
    val parentId = "vs-parent-$instanceId"
    val placeHolderId = "vs-placeholder-$instanceId"
    val headerId = "vs-header-$instanceId"
    var headerHeight by mutableStateOf(0)
    var itemSizeWH by mutableStateOf(0 to 0)
    var viewportWH by mutableStateOf(0 to 0)
    var scrollTop by mutableStateOf(0)

    /** The number of items in a row, 0 until the sizes are known. An item that is wider than the grid still has a row. */
    private val itemsPerRow: Int
        get() = when {
            itemSizeWH.first == 0 || itemSizeWH.second == 0 || viewportWH.first == 0 -> 0
            else -> (viewportWH.first / itemSizeWH.first).coerceAtLeast(1)
        }

    /** The space that is left in a row is spread between the items. */
    private val columnWidth: Int
        get() = if (itemsPerRow > 0) viewportWH.first / itemsPerRow else itemSizeWH.first

    fun calculateContainerSize(itemCount: Int): Pair<Int, Int> {
        val rows = if (itemsPerRow == 0) 0 else ceil(itemCount / itemsPerRow.toFloat()).toInt()
        return itemsPerRow * columnWidth to rows * itemSizeWH.second
    }

    /** The indices of the items to render for the current scroll offset. */
    fun getRenderedRange(itemCount: Int): IntRange {
        val height = viewportWH.second
        if (itemsPerRow == 0 || height == 0) return IntRange.EMPTY
        val rowHeight = itemSizeWH.second
        val top = (scrollTop - headerHeight).coerceAtLeast(0)
        val firstRow = (top / rowHeight - bufferPages).coerceAtLeast(0)
        val lastRow = (top + height) / rowHeight + bufferPages
        return firstRow * itemsPerRow..((lastRow + 1) * itemsPerRow - 1).coerceAtMost(itemCount - 1)
    }

    fun getItemPosition(index: Int): Pair<Int, Int> = index % itemsPerRow * columnWidth to index / itemsPerRow * itemSizeWH.second
}

@OptIn(ExperimentalComposeWebApi::class)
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
    val scroller = remember(bufferPages) { VirtualScrollerState(bufferPages) }

    Div(
        {
            id(scroller.parentId)
            attrs?.invoke(this)
            style {
                position(Position.Relative)
                overflowY("scroll")
                overflowX("hidden")
                if (!scrollbars) {
                    property("scrollbar-width", "none")
                }
            }
            onScroll { event ->
                val element = event.target as HTMLDivElement
                val top = element.scrollTop.toInt()
                scroller.scrollTop = top
                onScrolled(top)
            }
        },
    ) {
        ObserverResize(
            id = scroller.parentId,
            onDisposed = {
                scroller.viewportWH = 0 to 0
                scroller.scrollTop = 0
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
