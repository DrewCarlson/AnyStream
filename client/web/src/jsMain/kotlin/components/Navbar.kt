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
import anystream.LocalAnyStreamClient
import anystream.client.Attention
import anystream.client.attention
import anystream.components.activity.BiIcon
import anystream.components.together.DevicesButton
import anystream.screens.settings.SETTINGS_ADDRESS
import anystream.state.LocalRequestCounts
import anystream.util.ExternalClickMask
import anystream.util.rememberDomElement
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.Node

private const val SEARCH_PAGE = "/search"

/** Where the bar in front of a page has its full color. */
private const val TOPBAR_FADE_END = 100.0

/** Gives the bar more color the further the page behind it is scrolled. */
internal fun fadeTopbar(scrollTop: Double) {
    val bar = document.querySelector(".as-topbar") as? HTMLElement ?: return
    bar.style.setProperty("--as-scrolled", (scrollTop / TOPBAR_FADE_END).coerceIn(0.0, 1.0).toString())
}

@Composable
fun Navbar() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val currentPath by router.getPath("/")
    val isAuthenticated by client.user.authenticated
        .collectAsState(client.user.isAuthenticated())
    val navigation = LocalMobileNavigation.current
    // Both have a field of their own.
    val hasSearch = !isOnPage(currentPath, SEARCH_PAGE) && !isOnPage(currentPath, SETTINGS_ADDRESS)

    Div({ classes("as-topbar") }) {
        if (!isAuthenticated) return@Div
        if (navigation?.mobile == true) {
            MenuButton(navigation)
            TopbarLogo()
        } else if (hasSearch) {
            SearchBar()
        }
        Div({ classes("as-topbar-actions") }) {
            DevicesButton()
            if (navigation?.mobile == true && !isOnPage(currentPath, SEARCH_PAGE)) {
                CardLink(SEARCH_PAGE, {
                    classes("as-iconbtn")
                    attr("aria-label", "Search")
                }) { BiIcon("bi-search") }
            }
        }
    }
}

@Composable
private fun MenuButton(navigation: MobileNavigationState) {
    val client = LocalAnyStreamClient.current
    val attention by remember(client) { client.attention }.collectAsState(Attention())
    val requests = LocalRequestCounts.current
    val needsAttention = attention.count > 0
    val label = when {
        needsAttention -> "Menu, needs attention"
        requests.waiting > 0 || requests.news > 0 || requests.household > 0 -> "Menu, news about requests"
        else -> "Menu"
    }
    Button({
        classes("as-iconbtn", "position-relative", "as-topbar-menu")
        type(ButtonType.Button)
        attr("aria-label", label)
        attr("aria-controls", "primary-navigation")
        attr("aria-expanded", navigation.open.toString())
        onClick { navigation.open = true }
    }) {
        BiIcon("bi-list")
        if (label != "Menu") Div({ classes("as-iconbtn-badge") })
    }
}

@Composable
private fun TopbarLogo() {
    CardLink("/home", {
        classes("as-topbar-logo")
        attr("aria-label", "Home")
    }) { Img("/images/as-emblem.svg") }
}

@Composable
private fun SearchBar() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val focused = remember { mutableStateOf(false) }
    val inputRef = remember { mutableStateOf<HTMLInputElement?>(null) }
    var query by remember { mutableStateOf("") }
    var dropdownOpen by remember { mutableStateOf(false) }
    val debouncedQuery by produceState(query, query) {
        delay(320)
        value = query
    }

    var attempt by remember { mutableStateOf(0) }
    val searchState by produceState<SearchDropdownState>(SearchDropdownState.Loading, debouncedQuery, attempt) {
        value = SearchDropdownState.Loading
        val text = debouncedQuery.trim()
        if (text.isEmpty()) return@produceState
        value = try {
            val response = client.library.search(text)
            if (response.hasResult()) SearchDropdownState.Results(response) else SearchDropdownState.Empty
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            SearchDropdownState.Failed
        }
    }

    fun clearSearch() {
        query = ""
        dropdownOpen = false
        inputRef.value?.value = ""
        focused.value = false
    }

    fun goToSearchPage() {
        router.navigate(searchUrl(query))
        clearSearch()
    }
    val showDropdown = dropdownOpen && query.isNotBlank()

    Div({
        classes("as-topbar-search")
        onKeyDown { event ->
            if (event.key == "Escape") {
                clearSearch()
                inputRef.value?.focus()
            }
        }
        onFocusOut { event ->
            // Without a target it was a click on something in the dropdown, or the window lost the focus.
            val target = event.relatedTarget as? Node ?: return@onFocusOut
            if (!(event.currentTarget as Node).contains(target)) dropdownOpen = false
        }
    }) {
        val element by rememberDomElement()
        // Close the dropdown when the user clicks outside of the search wrapper.
        if (showDropdown) {
            DisposableEffect(element) {
                val element = element ?: return@DisposableEffect onDispose {}
                val mask = ExternalClickMask(element) { remove ->
                    if (!focused.value) {
                        dropdownOpen = false
                        remove()
                    }
                }
                mask.attachListener()
                onDispose { mask.detachListener() }
            }
        }

        Div({ classes("as-topbar-search-field") }) {
            BiIcon("bi-search", listOf("as-topbar-search-icon"))
            SearchInput {
                ref { newRef ->
                    inputRef.value = newRef
                    onDispose { inputRef.value = null }
                }
                value(query)
                placeholder("Search")
                attr("aria-label", "Search")
                classes("as-topbar-search-input")
                onFocusIn {
                    focused.value = true
                    if (query.isNotBlank()) dropdownOpen = true
                }
                onFocusOut { focused.value = false }
                onInput { event ->
                    query = event.value
                    dropdownOpen = event.value.isNotBlank()
                }
                onKeyDown { event ->
                    if (event.key == "Enter" && query.isNotBlank()) {
                        event.preventDefault()
                        goToSearchPage()
                    }
                }
            }
            if (query.isNotEmpty()) {
                Button(attrs = {
                    classes("as-topbar-clear-btn")
                    attr("type", "button")
                    attr("aria-label", "Clear search")
                    onClick {
                        clearSearch()
                        // The button goes away.
                        inputRef.value?.focus()
                    }
                }) { BiIcon("bi-x-lg") }
            }
        }

        if (showDropdown) {
            Div({ classes("as-topbar-search-dropdown") }) {
                SearchDropdown(
                    state = if (debouncedQuery.trim() == query.trim()) searchState else SearchDropdownState.Loading,
                    query = query,
                    onPick = { clearSearch() },
                    onRetry = {
                        // The button goes away.
                        inputRef.value?.focus()
                        attempt++
                    },
                )
            }
        }
    }
}
