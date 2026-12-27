/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

/** From this width on the menu is next to the pages, and the settings take its place. The styles have the same number. */
internal const val WIDE_MENU = 992

/** Below this width pages leave out what doesn't fit. */
internal const val SMALL_WINDOW = 768

private const val OPENING_TIME = 250L

internal class MobileNavigationState {
    /** Whether the menu is a drawer. */
    var mobile by mutableStateOf(window.innerWidth < WIDE_MENU)
    var isSmall by mutableStateOf(window.innerWidth < SMALL_WINDOW)
    var open by mutableStateOf(false)
}

internal val LocalMobileNavigation = staticCompositionLocalOf<MobileNavigationState?> { null }

/** @param hasMenu is false on pages for those who aren't signed in. */
@Composable
fun ResponsiveNavigation(
    hasMenu: Boolean,
    menu: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val state = remember { MobileNavigationState() }
    val router = Router.current
    val path by router.getPath("/")
    LaunchedEffect(path) { state.open = false }
    DisposableEffect(Unit) {
        val resize: (Event) -> Unit = {
            state.mobile = window.innerWidth < WIDE_MENU
            state.isSmall = window.innerWidth < SMALL_WINDOW
            if (!state.mobile) state.open = false
        }
        window.addEventListener("resize", resize)
        onDispose { window.removeEventListener("resize", resize) }
    }
    val modal = state.mobile && state.open
    LaunchedEffect(modal) {
        if (modal) {
            // An element can't get it while it is invisible.
            if (!prefersReducedMotion()) delay(OPENING_TIME)
            val panel = document.getElementById("primary-navigation")
            ((panel?.querySelector("[aria-current]") ?: document.getElementById("close-navigation")) as? HTMLElement)?.focus()
        }
    }
    DisposableEffect(modal) {
        if (!modal) return@DisposableEffect onDispose { }
        val previousFocus = document.activeElement as? HTMLElement
        val panel = document.getElementById("primary-navigation") as? HTMLElement
        val keydown: (Event) -> Unit = { event ->
            val key = event as KeyboardEvent
            when (key.key) {
                "Escape" -> {
                    key.preventDefault()
                    state.open = false
                }

                "Tab" -> {
                    val nodes = panel?.querySelectorAll("a[href], button:not([disabled]), input, select, [tabindex='0']")
                    val focusable = (0 until (nodes?.length ?: 0))
                        .mapNotNull { nodes?.item(it) as? HTMLElement }
                        .filter { it.getClientRects().isNotEmpty() }
                    val first = focusable.firstOrNull()
                    val last = focusable.lastOrNull()
                    if (key.shiftKey && (document.activeElement == first || document.activeElement == panel)) {
                        key.preventDefault()
                        last?.focus()
                    } else if (!key.shiftKey && document.activeElement == last) {
                        key.preventDefault()
                        first?.focus()
                    }
                }
            }
        }
        document.addEventListener("keydown", keydown)
        onDispose {
            document.removeEventListener("keydown", keydown)
            // Some browsers don't focus a button that is pressed with the mouse.
            val opener = previousFocus?.takeIf { it != document.body && it.getClientRects().isNotEmpty() }
            (opener ?: document.querySelector(".as-topbar-menu") as? HTMLElement)?.focus()
        }
    }
    CompositionLocalProvider(LocalMobileNavigation provides state) {
        Div({ classes("as-app-shell") }) {
            if (modal) {
                Div({
                    classes("as-navigation-backdrop")
                    attr("aria-hidden", "true")
                    onClick { state.open = false }
                })
            }
            Div({
                id("primary-navigation")
                classes("as-navigation-panel")
                if (modal) classes("is-open")
                if (state.mobile) {
                    attr("aria-label", "Menu")
                    attr("role", "dialog")
                    if (modal) {
                        attr("aria-modal", "true")
                    } else {
                        attr("inert", "")
                        attr("aria-hidden", "true")
                    }
                }
            }) {
                if (state.mobile) {
                    Button({
                        id("close-navigation")
                        classes("as-iconbtn", "as-navigation-close")
                        attr("type", "button")
                        attr("aria-label", "Close menu")
                        onClick { state.open = false }
                    }) { I({ classes("bi", "bi-x-lg") }) }
                }
                if (hasMenu) menu()
            }
            Div({
                classes("as-app-main")
                if (modal) attr("inert", "")
            }) { content() }
        }
    }
}
