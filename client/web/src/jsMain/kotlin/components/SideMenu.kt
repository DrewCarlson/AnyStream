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
import anystream.components.activity.ACTIVITY_PERMISSIONS
import anystream.components.activity.ActivityMenuRow
import anystream.components.activity.BiIcon
import anystream.components.activity.rememberActivitySnapshot
import anystream.models.Permission
import anystream.presentation.newepisodes.toBadge
import anystream.routing.OverviewPage
import anystream.screens.PLAYLIST_ICON
import anystream.screens.settings.HISTORY_ADDRESS
import anystream.screens.settings.SETTINGS_ADDRESS
import anystream.screens.settings.overviewAddress
import anystream.state.LocalRequestCounts
import anystream.util.RequestsMemory
import anystream.util.bootstrapIcon
import anystream.util.selectedBootstrapIcon
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.web.dom.*

private const val MENU_EXPANDED_KEY = "menu_expanded"

/** From this width on there is enough room for the labels. */
private const val WIDE_WINDOW = 1200

/** Whether [page] or something below it is open. */
internal fun isOnPage(
    path: String,
    page: String,
): Boolean = path.substringBefore('?').substringBefore('#').let { it == page || it.startsWith("$page/") }

/** The main menu. In narrow windows it is what the drawer shows. */
@Composable
fun SideMenu() {
    val client = LocalAnyStreamClient.current
    val permissions by remember {
        client.user.permissions.map { it.orEmpty() }
    }.collectAsState(client.user.userPermissions())
    val isMobile = LocalMobileNavigation.current?.mobile == true
    var isOpen by remember {
        mutableStateOf(localStorage.getItem(MENU_EXPANDED_KEY)?.toBoolean() ?: (window.innerWidth >= WIDE_WINDOW))
    }
    val isExpanded = isMobile || isOpen

    Aside({
        classes("as-sidebar")
        attr("aria-label", "Main menu")
        if (isExpanded) classes("is-expanded")
    }) {
        Div({ classes("as-sidebar-header") }) {
            HomeLink(isExpanded)
            if (!isMobile) {
                val label = if (isOpen) "Collapse menu" else "Expand menu"
                IconButton("bi-layout-sidebar", label, tooltipPlacement = "right") {
                    isOpen = !isOpen
                    localStorage.setItem(MENU_EXPANDED_KEY, isOpen.toString())
                }
            }
        }
        Nav({
            classes("as-sidebar-pages", MENU_SCROLL)
            attr("aria-label", "Pages")
        }) { Pages(permissions, isExpanded) }
        // Never scrolled away, as it tells why there is a dot on the menu button.
        Div({ classes("as-sidebar-footer") }) {
            MenuActivity(permissions, isExpanded)
            if (Permission.check(Permission.ManageTorrents, permissions)) {
                val waiting = LocalRequestCounts.current.waiting
                SideNavItem(
                    text = "Downloads",
                    icon = "bi-cloud-download",
                    path = "/downloads",
                    isExpanded = isExpanded,
                    selectedIcon = "bi-cloud-download-fill",
                    badge = waiting.toBadge(),
                    // Some of them were approved, but need somebody again.
                    badgeText = "requests: $waiting",
                )
            }
            if (OverviewPage.allowed(permissions).isNotEmpty()) ServerItem(isExpanded)
            SettingsItem(isExpanded)
        }
    }
}

/** What the server does, also below the list of settings. */
@Composable
internal fun MenuActivity(
    permissions: Set<Permission>,
    isExpanded: Boolean,
) {
    if (ACTIVITY_PERMISSIONS.none { Permission.check(it, permissions) }) return
    rememberActivitySnapshot()?.let { ActivityMenuRow(it, isExpanded) }
}

@Composable
private fun HomeLink(isExpanded: Boolean) {
    val navigation = LocalMobileNavigation.current
    CardLink("/home", {
        classes("as-sidebar-logo")
        attr("aria-label", "Home")
    }, afterClick = { navigation?.open = false }) {
        Img(if (isExpanded) "/images/as-logo.svg" else "/images/as-emblem.svg")
    }
}

@Composable
private fun Pages(
    permissions: Set<Permission>,
    isExpanded: Boolean,
) {
    val client = LocalAnyStreamClient.current
    val libraries by client.library.libraries.collectAsState()
    val canView = Permission.check(Permission.ViewCollection, permissions)
    PageGroup {
        SideNavItem("Home", "bi-house", "/home", isExpanded, selectedIcon = "bi-house-fill")
        SideNavItem("Search", "bi-search", "/search", isExpanded)
    }
    if (canView && libraries.isNotEmpty()) {
        PageGroup("Libraries".takeIf { isExpanded }) {
            libraries.forEach { library ->
                key(library.id) {
                    val kind = library.mediaKind
                    SideNavItem(library.name, kind.bootstrapIcon, "/library/${library.id}", isExpanded, kind.selectedBootstrapIcon)
                }
            }
        }
    }
    PageGroup("Lists".takeIf { isExpanded }) {
        YourLists(canView) { list, badge ->
            SideNavItem(
                text = list.title,
                icon = list.icon,
                path = list.address,
                isExpanded = isExpanded,
                selectedIcon = list.selectedIcon,
                badge = badge,
                badgeText = badge?.let { "$it new" },
            )
        }
    }
}

/** What a user collects, also on the page of the libraries. */
internal enum class YourList(
    val title: String,
    val icon: String,
    val selectedIcon: String,
    val address: String,
) {
    LIVE_TV("Live TV", "bi-tv", "bi-tv-fill", "/live-tv"),
    CALENDAR("Calendar", "bi-calendar-event", "bi-calendar-event-fill", CALENDAR_ADDRESS),
    WATCHLIST("Watchlist", "bi-bookmark", "bi-bookmark-fill", WATCHLIST_ADDRESS),
    PLAYLISTS("Playlists", PLAYLIST_ICON, PLAYLIST_ICON, "/playlists"),
    REQUESTS("Requests", "bi-inbox", "bi-inbox-fill", "/requests"),
    HISTORY("History", "bi-clock-history", "bi-clock-history", HISTORY_ADDRESS),
}

internal const val CALENDAR_ADDRESS = "/new-episodes"
internal const val WATCHLIST_ADDRESS = "/watchlist"

/** @param entry gets the number of new things in the list, if there are any */
@Composable
internal fun YourLists(
    canView: Boolean,
    entry: @Composable (list: YourList, badge: String?) -> Unit,
) {
    val client = LocalAnyStreamClient.current
    val unseenCount by client.newEpisodes.unseenCount.collectAsState()
    val hasLiveTv by client.tvReminders.isSupported.collectAsState()
    val own by client.requests.own.collectAsState()
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    // Who can download needs no list for it, unless there is something in it.
    val asks = own?.canRequest == true && !Permission.check(Permission.ManageTorrents, permissions.orEmpty())
    val userId = client.user.authedUser()?.id
    val memory = remember(userId) { RequestsMemory(userId) }
    val hasRequests = if (own == null) memory.isShown else asks || own?.latest?.isNotEmpty() == true
    LaunchedEffect(memory, own, hasRequests) { if (own?.userId == userId && userId != null) memory.isShown = hasRequests }
    YourList.entries.forEach { list ->
        if (!canView && list != YourList.HISTORY) return@forEach
        val isNew = list == YourList.CALENDAR
        // Older servers don't have them.
        if (isNew && unseenCount == null) return@forEach
        if (list == YourList.LIVE_TV && hasLiveTv != true) return@forEach
        val isRequests = list == YourList.REQUESTS
        if (isRequests && !hasRequests) return@forEach
        val newCount = when {
            isNew -> unseenCount
            isRequests -> own?.news?.size
            else -> null
        }
        key(list) { entry(list, newCount.toBadge()) }
    }
}

@Composable
private fun ServerItem(isExpanded: Boolean) {
    val client = LocalAnyStreamClient.current
    val attention by remember(client) { client.attention }.collectAsState(Attention())
    val badge = attention.count.toBadge()
    SideNavItem(
        text = "Server",
        icon = "bi-hdd-stack",
        path = overviewAddress(),
        isExpanded = isExpanded,
        selectedIcon = "bi-hdd-stack-fill",
        badge = badge,
        badgeText = badge?.let { "needs attention: $it" },
    )
}

@Composable
private fun SettingsItem(isExpanded: Boolean) {
    val client = LocalAnyStreamClient.current
    val currentPath by Router.current.getPath("/")
    val navigation = LocalMobileNavigation.current
    val user by client.user.user.collectAsState(client.user.authedUser())
    val name = user?.displayName.orEmpty()
    val waiting = LocalRequestCounts.current.household
    // The entry above has the pages about the server.
    val isActive = isOnPage(currentPath, SETTINGS_ADDRESS) && !isOnPage(currentPath, overviewAddress())
    key(isExpanded) {
        CardLink(SETTINGS_ADDRESS, {
            classes("as-sidenav-item", "as-menu-settings")
            if (isActive) {
                classes("active")
                attr("aria-current", "page")
            }
            if (!isExpanded) tooltip("Settings", "right")
            if (isExpanded || waiting > 0) {
                attr("aria-label", listOfNotNull("Settings", name, "requests: $waiting".takeIf { waiting > 0 }).joinToString())
            }
        }, afterClick = { navigation?.open = false }) {
            Avatar(name, size = 24, color = user?.avatarColor)
            if (isExpanded) {
                Div({ classes("as-sidenav-label") }) {
                    Div { Text("Settings") }
                    Div({ classes("as-sidenav-detail") }) { Text(name) }
                }
            }
            waiting.toBadge()?.let { Span({ classes("badge", "text-bg-primary", "as-sidenav-badge") }) { Text(it) } }
        }
    }
}

@Composable
private fun PageGroup(
    title: String? = null,
    content: @Composable () -> Unit,
) {
    Div({ classes("as-sidebar-group") }) {
        if (title != null) Div({ classes("as-sidebar-heading") }) { Text(title) }
        content()
    }
}

/** @param badgeText what the [badge] means, for screen readers. */
@Composable
private fun SideNavItem(
    text: String,
    icon: String,
    path: String,
    isExpanded: Boolean,
    selectedIcon: String = icon,
    badge: String? = null,
    badgeText: String? = badge,
) {
    val currentPath by Router.current.getPath("/")
    val navigation = LocalMobileNavigation.current
    val isActive = isOnPage(currentPath, path)
    // A tooltip is only added to a new element.
    key(isExpanded) {
        CardLink(path, {
            classes("as-sidenav-item")
            if (isActive) {
                classes("active")
                attr("aria-current", "page")
            }
            if (!isExpanded) tooltip(text, "right")
            // Otherwise the collapsed menu would only tell the number.
            if (badge != null) attr("aria-label", "$text, $badgeText")
        }, afterClick = { navigation?.open = false }) {
            BiIcon(if (isActive) selectedIcon else icon, listOf("as-sidenav-icon"))
            if (isExpanded) Span({ classes("as-sidenav-label") }) { Text(text) }
            if (badge != null) Span({ classes("badge", "text-bg-primary", "as-sidenav-badge") }) { Text(badge) }
        }
    }
}
