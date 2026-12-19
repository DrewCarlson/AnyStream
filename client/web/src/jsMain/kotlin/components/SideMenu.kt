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
import anystream.client.util.CursorPage
import anystream.components.activity.ActivitySidebarBlock
import anystream.components.activity.BiIcon
import anystream.components.activity.rememberActivityPager
import anystream.models.Permission
import anystream.models.UserPublic
import anystream.models.api.ActiveActivityView
import anystream.presentation.newepisodes.toBadge
import anystream.screens.PLAYLIST_ICON
import anystream.util.bootstrapIcon
import anystream.util.selectedBootstrapIcon
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement

private const val MENU_EXPANDED_KEY = "menu_expanded"

/** From this width on there is enough room for the labels. */
private const val WIDE_WINDOW = 1200

/** Whether [page] or something below it is open. */
internal fun isOnPage(
    path: String,
    page: String,
): Boolean = path.substringBefore('?').let { it == page || it.startsWith("$page/") }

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
        if (isExpanded) classes("is-expanded")
    }) {
        Div({ classes("as-sidebar-header") }) {
            HomeLink(isExpanded)
            if (!isMobile) {
                val label = if (isOpen) "Collapse the menu" else "Expand the menu"
                IconButton("bi-layout-sidebar", label, tooltipPlacement = "right") {
                    isOpen = !isOpen
                    localStorage.setItem(MENU_EXPANDED_KEY, isOpen.toString())
                }
            }
        }
        Nav({
            classes("as-sidebar-pages")
            attr("aria-label", "Pages")
        }) { Pages(permissions, isExpanded) }
        Div({ classes("as-sidebar-footer") }) {
            if (isExpanded && Permission.check(Permission.ConfigureSystem, permissions)) RunningActivity()
            SideNavItem("Settings", "bi-gear", "/settings", isExpanded, selectedIcon = "bi-gear-fill")
            AccountButton(permissions, isExpanded)
        }
    }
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
    val canDownload = Permission.check(Permission.ManageTorrents, permissions)
    val canManage = Permission.check(Permission.ManageCollection, permissions)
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
    if (canView) {
        PageGroup("Lists".takeIf { isExpanded }) {
            SideNavItem("Playlists", PLAYLIST_ICON, "/playlists", isExpanded)
        }
    }
    if (canDownload || canManage) {
        PageGroup("Manage".takeIf { isExpanded }) {
            if (canDownload) SideNavItem("Downloads", "bi-download", "/requests", isExpanded)
            if (canManage) {
                val openProblems by client.problems.openCount.collectAsState()
                LaunchedEffect(Unit) { client.problems.keepOpenCount() }
                SideNavItem("Problem reports", "bi-flag", "/problems", isExpanded, "bi-flag-fill", openProblems.toBadge())
            }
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

@Composable
private fun SideNavItem(
    text: String,
    icon: String,
    path: String,
    isExpanded: Boolean,
    selectedIcon: String = icon,
    badge: String? = null,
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
            if (badge != null) attr("aria-label", "$text: $badge")
        }, afterClick = { navigation?.open = false }) {
            BiIcon(if (isActive) selectedIcon else icon, listOf("as-sidenav-icon"))
            if (isExpanded) Span({ classes("as-sidenav-label") }) { Text(text) }
            if (badge != null) Span({ classes("badge", "text-bg-primary", "as-sidenav-badge") }) { Text(badge) }
        }
    }
}

/** Only shows something while the server works on the libraries. */
@Composable
private fun RunningActivity() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val navigation = LocalMobileNavigation.current
    val pager = rememberActivityPager<ActiveActivityView, Unit>("active") {
        CursorPage(listOf(client.activity.active()), null)
    }
    val page by pager.state.collectAsState()
    val open = { address: String ->
        router.navigate(address)
        navigation?.open = false
    }
    ActivitySidebarBlock(
        activity = page.items.firstOrNull() ?: ActiveActivityView(),
        onOpen = { open("/settings/library") },
        onOpenRun = { open("/settings/library/folders?run=${it.rootJobId}") },
    )
}

@Composable
private fun AccountButton(
    permissions: Set<Permission>,
    isExpanded: Boolean,
) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val navigation = LocalMobileNavigation.current
    val scope = rememberCoroutineScope()
    val authMutex = remember { Mutex() }
    val user: UserPublic? by client.user.user.collectAsState(null)
    val menu = rememberContextMenuState()

    fun open(address: String) {
        router.navigate(address)
        navigation?.open = false
    }

    fun signOut() {
        // The next user doesn't need the page of this one.
        router.navigate("/login")
        scope.launch { authMutex.withLock { client.user.logout() } }
    }
    val name = user?.displayName.orEmpty()
    val items = listOf(
        listOfNotNull(
            ContextMenuItem.action("Switch profile", icon = "bi-people") { open("/settings/profiles") },
            // The others have it among the pages.
            ContextMenuItem
                .action("Problem reports", icon = "bi-flag") { open("/problems") }
                .takeUnless { Permission.check(Permission.ManageCollection, permissions) },
            ContextMenuItem.link("Help", "https://docs.anystream.dev", icon = "bi-question-circle"),
        ),
        listOf(ContextMenuItem.action("Sign out", icon = "bi-box-arrow-right") { signOut() }),
    ).joinGroups()
    key(isExpanded) {
        Button({
            classes("as-sidenav-item", "as-sidenav-account")
            type(ButtonType.Button)
            val label = "Account of $name"
            if (isExpanded) attr("aria-label", label) else tooltip(label, "right")
            attr("aria-haspopup", "menu")
            attr("aria-expanded", menu.isOpen.toString())
            onClick { event ->
                if (menu.isOpen) menu.close() else menu.openFrom(event.currentTarget as HTMLElement, items)
            }
        }) {
            Avatar(name, size = 32, color = user?.avatarColor)
            if (isExpanded) {
                Div({ classes("as-sidenav-label") }) {
                    Div { Text(name) }
                    if (Permission.Global in permissions) Div({ classes("as-sidenav-detail") }) { Text("Administrator") }
                }
                BiIcon("bi-chevron-expand")
            }
        }
    }
    menu.Render()
}
