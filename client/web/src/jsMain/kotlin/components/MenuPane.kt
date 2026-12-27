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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.settings.focusInPlace
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.Div
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event

/** As long as the styles need for it. */
private const val MOTION_TIME = 200L
private const val FOCUS_CHECKS = 20

/** What each part of a menu scrolls with this class. */
internal const val MENU_SCROLL = "as-menu-scroll"

internal fun prefersReducedMotion(): Boolean = window.matchMedia("(prefers-reduced-motion: reduce)").matches

private class MenuPanes(
    var isSettings: Boolean,
) {
    /** The part that makes room for the other one. */
    var leaving by mutableStateOf<Boolean?>(null)
    var movesFocus = false
    val scrolled = mutableMapOf<Boolean, Double>()
}

/** Shows [main], or [settings] in its place. The new one pushes the other one out, in both directions. */
@Composable
fun MenuPane(
    isSettings: Boolean,
    main: @Composable () -> Unit,
    settings: @Composable () -> Unit,
) {
    val panes = remember { MenuPanes(isSettings) }
    if (panes.isSettings != isSettings) {
        panes.leaving = panes.isSettings.takeUnless { prefersReducedMotion() }
        panes.isSettings = isSettings
        // The old part can't have it any more once it is on its way.
        panes.movesFocus = document.activeElement?.closest(".as-menu-panes") != null
    }
    val leaving = panes.leaving
    LaunchedEffect(isSettings) {
        if (leaving != null) {
            delay(MOTION_TIME)
            panes.leaving = null
        }
    }
    Div({
        classes("as-menu-panes")
        if (leaving != null) classes("is-moving")
    }) {
        // Always in this order, so that none of them is moved in the page while its animation runs.
        listOf(false, true).forEach { pane ->
            if (pane != isSettings && pane != leaving) return@forEach
            key(pane) {
                Div({
                    classes("as-menu-pane")
                    if (pane) classes("is-settings")
                    if (pane != isSettings) {
                        classes("is-leaving")
                        attr("inert", "")
                        attr("aria-hidden", "true")
                    } else if (leaving != null) {
                        classes("is-entering")
                    }
                    ref { element ->
                        val onScroll: (Event) -> Unit = { event ->
                            (event.target as? Element)?.takeIf { it.classList.contains(MENU_SCROLL) }?.let {
                                panes.scrolled[pane] = it.scrollTop
                            }
                        }
                        element.querySelector(".$MENU_SCROLL")?.scrollTop = panes.scrolled[pane] ?: 0.0
                        // These events aren't passed on to the elements around, they can only be caught on their way.
                        element.addEventListener("scroll", onScroll, true)
                        onDispose { element.removeEventListener("scroll", onScroll, true) }
                    }
                }) { if (pane) settings() else main() }
            }
        }
    }
    LaunchedEffect(isSettings) {
        if (!panes.movesFocus) return@LaunchedEffect
        panes.movesFocus = false
        val target = if (isSettings) ".as-menu-pane.is-settings [aria-current]" else ".as-menu-pane:not(.is-settings) .as-menu-settings"
        // The address of the settings without a page only leads to one.
        repeat(FOCUS_CHECKS) {
            val entry = document.querySelector(target) as? HTMLElement
            // Without scrolling to it, which would stop the movement around it.
            if (entry != null) return@LaunchedEffect entry.focusInPlace()
            delay(25)
        }
    }
}
