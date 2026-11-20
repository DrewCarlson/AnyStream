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

import androidx.compose.runtime.*
import anystream.components.activity.BiIcon
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import web.resize.ResizeObserver
import kotlin.random.Random

/** A titled row that scrolls sideways. [items] need a unique [key]. */
@Composable
internal fun <T> MediaShelf(
    title: String,
    items: List<T>,
    key: (T) -> Any,
    itemBody: @Composable (T) -> Unit,
) {
    if (items.isEmpty()) return
    val titleId = remember { "shelf-${Random.nextInt(Int.MAX_VALUE)}" }
    var list by remember { mutableStateOf<HTMLElement?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }

    fun updateButtons() {
        val element = list ?: return
        canGoBack = element.scrollLeft > 1
        canGoForward = element.scrollLeft + element.clientWidth < element.scrollWidth - 1
    }

    Section({
        classes("as-shelf")
        attr("aria-labelledby", titleId)
    }) {
        Div({ classes("as-shelf-header") }) {
            H2({ id(titleId) }) { Text(title) }
            if (canGoBack || canGoForward) {
                ShelfButton("bi-chevron-left", canGoBack) { list?.scrollByPage(-1) }
                ShelfButton("bi-chevron-right", canGoForward) { list?.scrollByPage(1) }
            }
        }
        Ul({
            classes("as-shelf-items")
            onScroll { updateButtons() }
            ref { element ->
                list = element
                val observer = ResizeObserver { _, _ -> updateButtons() }
                observer.observe(element.unsafeCast<web.dom.Element>())
                onDispose {
                    observer.disconnect()
                    list = null
                }
            }
        }) {
            items.forEach { item ->
                key(key(item)) { Li { itemBody(item) } }
            }
        }
        DisposableEffect(items.size) {
            updateButtons()
            onDispose { }
        }
    }
}

/** Only for the mouse, the keyboard scrolls by moving through the items. */
@Composable
private fun ShelfButton(
    icon: String,
    isEnabled: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-iconbtn", "as-shelf-button")
        attr("type", "button")
        attr("tabindex", "-1")
        attr("aria-hidden", "true")
        if (!isEnabled) attr("disabled", "")
        onClick { onClick() }
    }) { BiIcon(icon) }
}

private fun HTMLElement.scrollByPage(direction: Int) {
    scrollLeft += direction * clientWidth * 0.85
}

@Composable
internal fun MediaShelfSkeleton(isWide: Boolean = false) {
    Div({
        classes("as-shelf")
        attr("aria-hidden", "true")
    }) {
        Div({ classes("as-shelf-header") }) { Div({ classes("as-poster-skeleton-line", "as-shimmer") }) }
        Div({ classes("as-shelf-items") }) { repeat(12) { PosterCardSkeleton(isWide) } }
    }
}
