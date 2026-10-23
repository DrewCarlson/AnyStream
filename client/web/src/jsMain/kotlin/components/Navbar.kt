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
import anystream.models.api.SearchResponse
import anystream.util.ExternalClickMask
import anystream.util.rememberDomElement
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import js.uri.encodeURIComponent
import kotlinx.coroutines.delay
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement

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
            Div({ classes("flex-grow-1") })
            IconActionButton("bi-bell", "Notifications", showBadge = false)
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

    val searchResponse by produceState<SearchResponse?>(null, debouncedQuery) {
        value = debouncedQuery.trim().takeIf { it.isNotEmpty() }?.let { q ->
            runCatching { client.library.search(q) }.getOrNull()
        }
    }

    val resolvedState: SearchDropdownState = when {
        query.isBlank() -> SearchDropdownState.Loading
        debouncedQuery.trim() != query.trim() -> SearchDropdownState.Loading
        searchResponse == null -> SearchDropdownState.Loading
        !searchResponse!!.hasResult() -> SearchDropdownState.Empty
        else -> SearchDropdownState.Results(searchResponse!!)
    }

    fun clearSearch() {
        query = ""
        dropdownOpen = false
        inputRef.value?.value = ""
        focused.value = false
    }

    fun goToSearchPage() {
        val q = query.trim()
        focused.value = false
        dropdownOpen = false
        if (q.isNotEmpty()) {
            router.navigate("/search?q=${encodeURIComponent(q)}")
        } else {
            router.navigate("/search")
        }
        // Clear the topbar's local state now that the handoff is committed.
        query = ""
        inputRef.value?.value = ""
    }
    val showDropdown = dropdownOpen && query.isNotBlank() && !hidden

    Div({
        classes("as-topbar-search")
        if (hidden) classes("hidden")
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
                    } else if (event.key == "Escape") {
                        clearSearch()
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
                    state = resolvedState,
                    query = query,
                    onSeeAll = { goToSearchPage() },
                    onPick = { clearSearch() },
                    onRequest = { goToSearchPage() },
                )
            }
        }
    }
}
