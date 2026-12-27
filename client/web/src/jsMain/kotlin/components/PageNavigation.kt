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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.util.BrowserTitle
import js.objects.unsafeJso
import kotlinx.browser.document
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.ElementScope
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.MutationObserver
import org.w3c.dom.MutationObserverInit

internal const val PAGE_CONTENT = "page-content"

/**
 * The settings menu stays next to the pages that are chosen in it, and leaving it leads to its entry in the main menu.
 * A page of the settings focuses the setting that a link leads to.
 */
private const val KEEPS_FOCUS = "input, textarea, select, [role=dialog], .as-settings-menu, .as-settings-view, .as-menu-settings"
private const val HEADING_CHECKS = 100

private fun Element.pageHeading() = querySelector("h1") as? HTMLElement

private fun HTMLElement.moveFocusHere(preventScroll: Boolean) {
    tabIndex = -1
    asDynamic().focus(unsafeJso<dynamic> { this.preventScroll = preventScroll })
}

internal fun focusPage(preventScroll: Boolean = true) {
    val content = document.getElementById(PAGE_CONTENT) as? HTMLElement
    (content?.pageHeading() ?: content)?.moveFocusHere(preventScroll)
}

/** Shown when it gets the focus, for those who don't want to go through the menu with the keyboard on every page. */
@Composable
internal fun SkipLink() {
    Button({
        classes("as-skip-link")
        attr("type", "button")
        onClick {
            focusPage(preventScroll = false)
        }
    }) { Text("Skip to content") }
}

/**
 * Shows the heading of the page in the browser tab, and moves the focus to it when [path] changes. Belongs around all pages.
 *
 * @param path the same as long as the page is, also while a dialog of it has an address
 */
@Composable
internal fun <T : HTMLElement> ElementScope<T>.PageHeadingEffects(path: String) {
    DisposableEffect(Unit) {
        val content = scopeElement
        val update = { BrowserTitle.page = content.pageHeading()?.textContent?.trim() }
        val observer = MutationObserver { _, _ -> update() }
        observer.observe(content, MutationObserverInit(childList = true, characterData = true, subtree = true))
        update()
        onDispose {
            observer.disconnect()
            BrowserTitle.page = null
        }
    }
    var lastPath by remember { mutableStateOf(path) }
    LaunchedEffect(path) {
        // The start page only leads to another one.
        val isNavigation = path != lastPath && lastPath != "/"
        lastPath = path
        if (isNavigation) focusPageHeading()
    }
}

/** Leaves the focus alone when the page has a field for it, or when the user moves on while the page is loaded. */
private suspend fun focusPageHeading() {
    // Menus give it back when they close.
    delay(50)
    val start = document.activeElement
    if (start?.closest(KEEPS_FOCUS) != null) return
    repeat(HEADING_CHECKS) {
        val active = document.activeElement
        if (active != null && active != document.body && active != start) return
        val heading = document.getElementById(PAGE_CONTENT)?.pageHeading()
        if (heading != null) return heading.moveFocusHere(preventScroll = true)
        delay(50)
    }
}
