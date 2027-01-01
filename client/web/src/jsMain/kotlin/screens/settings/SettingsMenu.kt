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
package anystream.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.client.Attention
import anystream.client.attention
import anystream.components.Avatar
import anystream.components.CardLink
import anystream.components.LocalMobileNavigation
import anystream.components.MENU_SCROLL
import anystream.components.MenuActivity
import anystream.components.TextSkeleton
import anystream.components.activity.BiIcon
import anystream.components.settings.QuestionFrame
import anystream.components.settings.focusInPlace
import anystream.components.settings.settingIcon
import anystream.playerMediaLinkId
import anystream.presentation.newepisodes.toBadge
import anystream.presentation.settings.pages.SettingPageModel
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.pages.SettingSearchModel
import anystream.presentation.settings.pages.SettingSectionModel
import anystream.presentation.settings.pages.SettingsModel
import anystream.util.BrowserTitle
import app.softwork.routingcompose.Router
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement
import org.w3c.dom.Node
import org.w3c.dom.asList
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent

private const val HOME = "/home"
private const val LAST_PAGE_KEY = "settings_page"
private const val FIRST_PAGE = "account"
private const val SEARCH_FIELD = "as-settings-menu-field"
private const val SEARCH_CHECKS = 40
private const val SKELETON_ROWS = 5
private const val SERVER_SECTION = "server"
internal const val OVERVIEW_PAGE = "overview"

/** Where the settings were opened from. */
object LastPlace {
    private var address = HOME

    /** The name of that page, for the way back to it. */
    internal var title by mutableStateOf("Home")
        private set

    /** Each [path] outside of the settings. */
    fun remember(path: String) {
        address = path
    }

    /** Before the settings take its place in the title. */
    internal fun rememberTitle() {
        title = BrowserTitle.page?.ifBlank { null } ?: "Home"
    }

    fun leave(): String = address

    /** The page of the settings that was open last. */
    internal var page: String
        get() = localStorage.getItem(LAST_PAGE_KEY) ?: FIRST_PAGE
        set(value) = localStorage.setItem(LAST_PAGE_KEY, value)

    /** Only an own page is there for everybody. */
    internal fun forgetPage() = localStorage.removeItem(LAST_PAGE_KEY)

    /** For the next user, who may not see any of it. */
    internal fun clear() {
        address = HOME
        title = "Home"
        forgetPage()
    }
}

/**
 * All pages of the settings. In wide windows it has the place of the main menu, otherwise it is a page.
 *
 * @param activePage null when none of them is open
 * @param onLeave after the way back was chosen
 */
@Composable
fun SettingsMenu(
    model: SettingsModel,
    activePage: String?,
    onLeave: () -> Unit,
) {
    val isPage = LocalMobileNavigation.current?.mobile == true
    var element by remember { mutableStateOf<HTMLElement?>(null) }
    // Its entry doesn't have to be brought into view.
    var chosen by remember { mutableStateOf<String?>(null) }
    val results = model.search.results
    Div({
        classes("as-settings-menu")
        if (isPage) classes("is-page")
        ref {
            element = it
            onDispose { element = null }
        }
    }) {
        if (isPage) {
            Div({ classes("as-page-header") }) { H1 { Text("Settings") } }
        } else {
            CardLink(LastPlace.leave(), { classes("as-settings-menu-back") }, afterClick = onLeave) {
                BiIcon("bi-chevron-left")
                Span { Text("Back to ${LastPlace.title}") }
            }
            H2({ classes("as-settings-menu-title") }) { Text("Settings") }
        }
        Person()
        SettingsSearch(model.search, element)
        Nav({
            classes(MENU_SCROLL)
            attr("aria-label", "Settings")
        }) {
            if (results != null) {
                SearchResults(results, model.search.emptyText)
            } else {
                Sections(model, activePage) { chosen = it }
                SignOut()
            }
        }
        if (!isPage) {
            val client = LocalAnyStreamClient.current
            val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
            Div({ classes("as-sidebar-footer") }) { MenuActivity(permissions.orEmpty(), isExpanded = true) }
        }
    }
    LaunchedEffect(activePage, element) {
        val isChosenHere = chosen == activePage
        chosen = null
        if (!isChosenHere && !isPage) element?.showActiveEntry()
    }
}

/** Only the list is scrolled, as the menu can still be on its way into the window. */
private fun HTMLElement.showActiveEntry() {
    val list = querySelector(".$MENU_SCROLL") ?: return
    val entry = list.querySelector("[aria-current]") ?: return
    val top = entry.getBoundingClientRect().top - list.getBoundingClientRect().top
    if (top < 0 || top + entry.clientHeight > list.clientHeight) list.scrollTop += top - list.clientHeight / 2
}

@Composable
private fun Person() {
    val client = LocalAnyStreamClient.current
    val user by client.user.user.collectAsState(client.user.authedUser())
    val name = user?.displayName.orEmpty()
    var isSwitching by remember { mutableStateOf(false) }
    Button({
        classes("as-settings-menu-person")
        type(ButtonType.Button)
        attr("aria-haspopup", "dialog")
        attr("aria-label", "$name, switch profile")
        onClick { isSwitching = true }
    }) {
        Avatar(name, size = 32, color = user?.avatarColor)
        Span({ classes("as-sidenav-label") }) { Text(name) }
        Span({ classes("as-settings-menu-switch") }) { Text("Switch") }
    }
    if (isSwitching) ProfileSwitcher(onClose = { isSwitching = false })
}

@Composable
private fun SettingsSearch(
    search: SettingSearchModel,
    menu: HTMLElement?,
) {
    var isFocused by remember { mutableStateOf(false) }
    Div({
        classes("as-settings-menu-search")
        onFocusIn { isFocused = true }
        onFocusOut { event ->
            // Without a target the window lost the focus, or something was pressed that can't have it.
            val next = event.relatedTarget as? Node
            isFocused = next != null && (event.currentTarget as Node).contains(next)
        }
    }) {
        Div({ classes("as-topbar-search-field") }) {
            BiIcon("bi-search", listOf("as-topbar-search-icon"))
            Input(InputType.Search) {
                classes("as-topbar-search-input", SEARCH_FIELD)
                attr("aria-label", "Search settings")
                placeholder("Search settings")
                value(search.query)
                onInput { search.onQuery(it.value) }
                onKeyDown { event ->
                    when (event.key) {
                        "ArrowDown" -> {
                            event.preventDefault()
                            menu?.entries()?.firstOrNull()?.focus()
                        }

                        "Escape" -> {
                            if (search.query.isNotEmpty()) {
                                event.preventDefault()
                                search.onQuery("")
                            }
                        }
                    }
                }
            }
            if (search.query.isNotEmpty()) {
                Button({
                    classes("as-topbar-clear-btn")
                    type(ButtonType.Button)
                    attr("aria-label", "Clear search")
                    onClick {
                        search.onQuery("")
                        // The button goes away.
                        (menu?.querySelector(".$SEARCH_FIELD") as? HTMLElement)?.focus()
                    }
                }) { BiIcon("bi-x-lg") }
            }
        }
        if (isFocused || search.query.isNotBlank() || search.isChangedOnly) {
            Label(attrs = {
                classes("as-settings-menu-changed")
                // Otherwise it would be gone before the button of the mouse is released.
                onMouseDown { it.preventDefault() }
            }) {
                Span { Text("Only changed settings") }
                SettingsToggle(search.isChangedOnly, onCheckedChange = search.onChangedOnly)
            }
        }
    }
    MoveWithArrows(menu)
}

private fun HTMLElement.entries(): List<HTMLElement> =
    querySelectorAll(".$MENU_SCROLL a, .$MENU_SCROLL button").asList().filterIsInstance<HTMLElement>()

/** Up from the first entry leads back to the search. */
@Composable
private fun MoveWithArrows(menu: HTMLElement?) {
    DisposableEffect(menu) {
        if (menu == null) return@DisposableEffect onDispose { }
        val onKeyDown: (Event) -> Unit = onKeyDown@{ event ->
            // The search has moved it already.
            if (event.defaultPrevented) return@onKeyDown
            val step = when ((event as KeyboardEvent).key) {
                "ArrowDown" -> 1
                "ArrowUp" -> -1
                else -> return@onKeyDown
            }
            val entries = menu.entries()
            val index = entries.indexOf(document.activeElement as? HTMLElement)
            if (index < 0) return@onKeyDown
            event.preventDefault()
            val next = if (index + step < 0) menu.querySelector(".$SEARCH_FIELD") as? HTMLElement else entries.getOrNull(index + step)
            next?.focus()
        }
        menu.addEventListener("keydown", onKeyDown)
        onDispose { menu.removeEventListener("keydown", onKeyDown) }
    }
}

@Composable
private fun Sections(
    model: SettingsModel,
    activePage: String?,
    onChoose: (page: String) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val attention by remember(client) { client.attention }.collectAsState(Attention())
    // The settings for everyone come after the own ones, also while they are loaded.
    val hasServer = model.sections.any { it.id == SERVER_SECTION }
    model.sections.forEachIndexed { index, section ->
        key(section.id) { MenuSection(section, activePage, attention.count, onChoose) }
        if (index == 0 && !hasServer && model.isLoadingPages) MenuSkeleton()
    }
}

@Composable
private fun MenuSkeleton() {
    Div({
        classes("as-settings-menu-section")
        attr("role", "status")
        attr("aria-label", "Loading")
    }) {
        repeat(SKELETON_ROWS) { Div({ classes("as-settings-menu-entry") }) { TextSkeleton() } }
    }
}

@Composable
private fun MenuSection(
    section: SettingSectionModel,
    activePage: String?,
    attention: Int,
    onChoose: (page: String) -> Unit,
) {
    if (section.pages.isEmpty()) return
    Div({ classes("as-settings-menu-section") }) {
        section.title?.let { title ->
            Div({
                classes("as-sidebar-heading")
                // The list has the same name.
                attr("aria-hidden", "true")
            }) { Text(title) }
        }
        Ul({
            classes("list-unstyled")
            section.title?.let { attr("aria-label", it) }
        }) {
            section.pages.forEach { page ->
                key(page.id) {
                    Li { MenuEntry(page, page.id == activePage, attention.takeIf { page.id == OVERVIEW_PAGE } ?: 0, onChoose) }
                }
            }
        }
    }
}

@Composable
private fun MenuEntry(
    page: SettingPageModel,
    isActive: Boolean,
    attention: Int,
    onChoose: (page: String) -> Unit,
) {
    val isPage = LocalMobileNavigation.current?.mobile == true
    val badge = (attention + page.requests).toBadge()
    CardLink(settingsAddress(page.id), {
        classes("as-settings-menu-entry")
        if (isActive) {
            classes("active")
            attr("aria-current", "page")
        }
        if (badge != null) attr("aria-label", "${page.title}, ${if (attention > 0) "needs attention" else "requests"}: $badge")
    }, afterClick = { onChoose(page.id) }) {
        BiIcon(settingIcon(page.icon ?: page.id))
        Span({ classes("as-sidenav-label") }) { Text(page.title) }
        if (badge != null) Span({ classes("badge", "text-bg-primary") }) { Text(badge) }
        if (isPage) BiIcon("bi-chevron-right", listOf("as-settings-menu-chevron"))
    }
}

@Composable
private fun SearchResults(
    results: List<SettingResult>,
    emptyText: String,
) {
    // Always there, as screen readers only announce changes of its text.
    P({
        classes("as-settings-menu-empty")
        attr("role", "status")
    }) { if (results.isEmpty()) Text(emptyText) }
    if (results.isEmpty()) return
    Ul({
        classes("list-unstyled")
        attr("aria-label", "Results")
    }) {
        results.forEach { result ->
            Li {
                CardLink(result.address, { classes("as-settings-menu-result") }) {
                    BiIcon(settingIcon(result.icon))
                    Div({ classes("as-sidenav-label") }) {
                        Div { Text(result.title) }
                        val place = result.path.joinToString(", ").ifEmpty { null }
                        Div({ classes("as-sidenav-detail") }) { Text(listOfNotNull(result.text, place).joinToString(" · ")) }
                    }
                }
            }
        }
    }
}

internal val SettingResult.address: String
    get() {
        val entry = entry
        val thing = entry?.thing
        val place = place
        return when {
            entry != null && thing != null -> thingAddress(thing, entry.id)
            entry?.overviewPage != null -> overviewAddress(entry.overviewPage)
            place != null -> settingsAddress(place.pageId, place.id ?: place.groupId)
            else -> SETTINGS_ADDRESS
        }
    }

@Composable
private fun SignOut() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    val changes = LocalUnsavedChanges.current
    var isAsking by remember { mutableStateOf(false) }
    var isBusy by remember { mutableStateOf(false) }
    Div({ classes("as-settings-menu-section") }) {
        Button({
            classes("as-settings-menu-entry")
            type(ButtonType.Button)
            attr("aria-haspopup", "dialog")
            onClick { isAsking = true }
        }) {
            BiIcon("bi-box-arrow-right")
            Span({ classes("as-sidenav-label") }) { Text("Sign out") }
        }
    }
    if (!isAsking) return

    fun signOut() {
        isBusy = true
        LastPlace.clear()
        // The next user doesn't need the page of this one.
        router.navigate("/login")
        scope.launch { client.user.logout() }
    }
    QuestionFrame(
        title = "Sign out?",
        text = null,
        confirm = "Sign out",
        isBusy = isBusy,
        onConfirm = {
            // What isn't saved is asked for first, and keeping it keeps the user signed in.
            if (changes.canLeave("/login", ::signOut)) signOut() else isAsking = false
        },
        onDismiss = { isAsking = false },
    )
}

/** Ctrl or Cmd K opens the search of the settings on every page, / only in the settings. */
@Composable
internal fun SettingsSearchKeys(isInSettings: Boolean) {
    val navigation = LocalMobileNavigation.current
    val router = Router.current
    val scope = rememberCoroutineScope()
    val path by router.getPath("/")
    val currentIsInSettings by rememberUpdatedState(isInSettings)
    val focus = remember(scope) { SearchFocus(scope) }
    DisposableEffect(router, navigation) {
        val onKeyDown: (Event) -> Unit = onKeyDown@{ event ->
            val key = event as KeyboardEvent
            if (key.defaultPrevented || key.altKey) return@onKeyDown
            val isShortcut = (key.ctrlKey || key.metaKey) && !key.shiftKey && key.key.lowercase() == "k"
            val isSlash = key.key == "/" && !key.ctrlKey && !key.metaKey && currentIsInSettings && !isTyping()
            if (!isShortcut && !isSlash) return@onKeyDown
            val isCovered = (navigation?.mobile == true && navigation.open) || playerMediaLinkId.value != null ||
                pathParts(path).firstOrNull() == "read" || document.querySelector("dialog[open]") != null
            if (isCovered) return@onKeyDown
            event.preventDefault()
            // Pages in narrow windows don't have the search next to them.
            if (findSearchField() == null) router.navigate(SETTINGS_ADDRESS)
            focus.request()
        }
        document.addEventListener("keydown", onKeyDown)
        onDispose { document.removeEventListener("keydown", onKeyDown) }
    }
}

private fun findSearchField() = document.querySelector(".as-settings-menu:not([inert] *) .$SEARCH_FIELD") as? HTMLElement

private fun isTyping(): Boolean = document.activeElement?.closest("input, textarea, select, [contenteditable]") != null

private class SearchFocus(
    private val scope: CoroutineScope,
) {
    private var job: Job? = null

    /** Once the search is there, also when its menu only comes in now. */
    fun request() {
        job?.cancel()
        job = scope.launch {
            repeat(SEARCH_CHECKS) {
                val field = findSearchField()
                if (field != null) {
                    field.focusInPlace()
                    return@launch
                }
                delay(25)
            }
        }
    }
}
