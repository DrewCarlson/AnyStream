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
import anystream.components.together.DevicesButton
import anystream.util.ExternalClickMask
import anystream.util.rememberDomElement
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.Node

@Composable
fun Navbar() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val currentPath by router.getPath("/")
    val isAuthenticated by client.user.authenticated
        .collectAsState(client.user.isAuthenticated())
    val isSearchPage = currentPath.startsWith("/search")

    Div(
        {
            classes("as-topbar", "d-flex", "align-items-center", "gap-3", "w-100")
            style {
                position(Position.Sticky)
                top(0.px)
                property("z-index", 20)
                paddingTop(16.px)
                paddingBottom(16.px)
                paddingLeft(24.px)
                paddingRight(24.px)
                background("linear-gradient(to bottom, var(--bs-body-bg) 30%, transparent)")
                property("backdrop-filter", "blur(12px)")
                property("-webkit-backdrop-filter", "blur(12px)")
            }
        },
    ) {
        if (isAuthenticated) {
            val navigation = LocalMobileNavigation.current
            if (navigation?.mobile == true) {
                Button({
                    classes("as-iconbtn", "as-menu-toggle")
                    attr("type", "button")
                    attr("aria-label", "Open navigation")
                    attr("aria-controls", "primary-navigation")
                    attr("aria-expanded", navigation.open.toString())
                    onClick { navigation.open = true }
                }) { I({ classes("bi", "bi-list") }) }
            }
            SearchBar(hidden = isSearchPage)
            Div({ classes("d-flex", "gap-2", "ms-auto") }) {
                DevicesButton()
                IconActionButton("bi-bell", "Notifications", showBadge = false)
            }
        }
    }
}

@Composable
private fun IconActionButton(
    icon: String,
    label: String,
    showBadge: Boolean = false,
) {
    A(
        attrs = {
            classes("as-iconbtn", "position-relative")
            tooltip(label, "bottom")
        },
    ) {
        I({ classes("bi", icon) })
        if (showBadge) {
            Span(
                {
                    classes("position-absolute")
                    style {
                        top(6.px)
                        right(6.px)
                        width(8.px)
                        height(8.px)
                        borderRadius(50.percent)
                        background("var(--bs-primary)")
                        property("box-shadow", "0 0 0 2px var(--bs-body-bg)")
                    }
                },
            )
        }
    }
}

@Composable
private fun SearchBar(hidden: Boolean = false) {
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
        // Clear the topbar's local state now that the handoff is committed.
        clearSearch()
    }
    val showDropdown = dropdownOpen && query.isNotBlank() && !hidden

    Div({
        classes("as-topbar-search")
        if (hidden) classes("hidden")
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
                onDispose { mask.dispose() }
            }
        }

        Div({ classes("as-topbar-search-field") }) {
            I({ classes("bi", "bi-search", "as-topbar-search-icon") })
            SearchInput {
                ref { newRef ->
                    inputRef.value = newRef
                    onDispose { inputRef.value = null }
                }
                value(query)
                placeholder("Search…")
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
                    onClick { clearSearch() }
                }) {
                    I({ classes("bi", "bi-x-lg") })
                }
            } else {
                // Span({ classes("as-kbd") }) { Text("⌘K") }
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
