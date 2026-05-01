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
import anystream.LocalAnyStreamClient
import anystream.libs.PopperElement
import anystream.libs.popperOptions
import anystream.models.Permission
import anystream.models.Stage
import anystream.models.api.ActivityEventView
import anystream.models.api.ScanStateView
import anystream.models.api.ScanSummaryView
import anystream.util.ExternalClickMask
import anystream.util.bootstrapIcon
import anystream.util.tooltip
import app.softwork.routingcompose.Router
import kotlinx.browser.localStorage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jetbrains.compose.web.attributes.ATarget
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.target
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import kotlin.time.Duration.Companion.seconds

private const val MENU_EXPANDED_KEY = "menu_expanded"
private const val EXPANDED_WIDTH = 232
private const val COLLAPSED_WIDTH = 64

@Composable
fun SideMenu() {
    val client = LocalAnyStreamClient.current
    val libraries by client.library.libraries.collectAsState()
    val permissions by remember {
        client.user.permissions.map { it.orEmpty() }
    }.collectAsState(client.user.userPermissions())
    val user by client.user.user.collectAsState(null)
    val serverUrl by client.core.serverUrlFlow.collectAsState()

    var expanded by remember {
        mutableStateOf(localStorage.getItem(MENU_EXPANDED_KEY)?.toBoolean() == true)
    }
    val showSystemDetails = remember(permissions) {
        Permission.check(Permission.ConfigureSystem, permissions)
    }

    Aside(
        {
            classes(
                "d-flex",
                "flex-column",
                "flex-shrink-0",
                "border-end",
                "bg-dark-translucent",
                "h-100",
            )
            style {
                property("transition", "width .2s ease-in-out 0s")
                val w = if (expanded) EXPANDED_WIDTH else COLLAPSED_WIDTH
                width(w.px)
                minWidth(w.px)
                overflow("hidden")
                property("backdrop-filter", "blur(8px)")
                property("-webkit-backdrop-filter", "blur(8px)")
            }
        },
    ) {
        SideMenuHeader(expanded)

        CollapseToggleRow(expanded) {
            expanded = !expanded
            localStorage.setItem(MENU_EXPANDED_KEY, expanded.toString())
        }

        Div(
            {
                classes("d-flex", "flex-column", "flex-grow-1", "overflow-auto", "gap-1")
                style {
                    paddingLeft(8.px)
                    paddingRight(8.px)
                }
            },
        ) {
            SectionLabel("Library", expanded)

            SideNavItem("Home", "bi-house", "/home", expanded)
            SideNavItem("Search", "bi-search", "/search", expanded)

            if (Permission.check(Permission.ViewCollection, permissions)) {
                libraries.forEach { library ->
                    SideNavItem(
                        text = library.name,
                        icon = library.mediaKind.bootstrapIcon,
                        path = "/library/${library.id}",
                        expanded = expanded,
                    )
                }
            }

            if (Permission.check(Permission.ManageTorrents, permissions)) {
                SideNavItem("Requests", "bi-cloud-arrow-down", "/requests", expanded)
            }

            if (showSystemDetails) {
                SideNavItem("Settings", "bi-gear", "/settings", expanded)
            }
        }

        if (expanded && showSystemDetails) {
            ServerPanel(serverUrl)
        }

        ProfileRow(
            displayName = user?.displayName,
            expanded = expanded,
        )
    }
}

@Composable
private fun SideMenuHeader(expanded: Boolean) {
    val router = Router.current
    Div(
        {
            classes("d-flex", "align-items-center")
            style {
                paddingTop(20.px)
                paddingBottom(8.px)
                paddingLeft(18.px)
                paddingRight(12.px)
            }
        },
    ) {
        A(
            attrs = {
                classes("d-flex", "align-items-center")
                style {
                    cursor("pointer")
                    overflow("hidden")
                    height(32.px)
                    width(if (expanded) 132.px else 28.px)
                }
                onClick { router.navigate("/home") }
            },
        ) {
            Img(src = "/images/as-logo.svg") {
                style {
                    height(32.px)
                    maxWidth("none")
                    flexShrink(0)
                    property("transition", "opacity 0.15s ease-in-out")
                    opacity(if (expanded) 1 else 0)
                }
            }
            Img(src = "/images/as-emblem.svg") {
                style {
                    height(30.px)
                    maxWidth("none")
                    position(Position.Absolute)
                    marginLeft(1.px)
                }
            }
        }
    }
}

@Composable
private fun CollapseToggleRow(
    expanded: Boolean,
    onToggle: () -> Unit,
) {
    A(
        attrs = {
            classes("as-sidenav-item")
            if (!expanded) tooltip("Expand", "right")
            style {
                margin(4.px, 8.px, 8.px)
                opacity(0.7)
            }
            onClick { onToggle() }
        },
    ) {
        I(
            {
                classes("bi", "as-sidenav-icon")
                if (expanded) {
                    classes("bi-chevron-double-left")
                } else {
                    classes("bi-chevron-double-right")
                }
            },
        )
        if (expanded) {
            Span({ classes("ms-2", "text-truncate") }) { Text("Collapse") }
        }
    }
}

@Composable
private fun SectionLabel(
    text: String,
    expanded: Boolean,
) {
    if (!expanded) return
    Div(
        {
            classes("text-uppercase", "fw-bold")
            style {
                fontSize(10.px)
                letterSpacing(1.4.px)
                opacity(0.55)
                paddingLeft(14.px)
                paddingRight(14.px)
                marginTop(14.px)
                marginBottom(6.px)
            }
        },
    ) { Text(text) }
}

@Composable
private fun SideNavItem(
    text: String,
    icon: String,
    path: String,
    expanded: Boolean,
) {
    val router = Router.current
    val currentPath by router.getPath("/")
    val isActive = remember(currentPath, path) { currentPath.startsWith(path) }
    A(
        attrs = {
            classes("as-sidenav-item")
            if (isActive) {
                classes("active")
                attr("aria-current", "page")
            }
            if (!expanded) tooltip(text, "right")
            onClick { router.navigate(path) }
        },
    ) {
        I({ classes("bi", icon, "as-sidenav-icon") })
        if (expanded) {
            Span({ classes("ms-2", "text-truncate") }) { Text(text) }
        }
    }
}

@Composable
private fun ActivitySidebarBlock() {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    // One HTTP hydration on mount; live updates land via WS. The server
    // debounces per-scan progress events at 250ms, so a chatty scan can't
    // flood the connection.
    val scansById = remember { mutableStateMapOf<Long, ScanSummaryView>() }
    LaunchedEffect(Unit) {
        runCatching { client.activity.sidebar().scans }.onSuccess { rows ->
            scansById.clear()
            rows.forEach { scansById[it.rootJobId] = it }
        }
    }
    LaunchedEffect(Unit) {
        client.activity.events.collect { event ->
            when (event) {
                is ActivityEventView.ScanProgressUpdate -> {
                    if (event.summary.state == ScanStateView.Running) {
                        scansById[event.summary.rootJobId] = event.summary
                    } else {
                        scansById.remove(event.summary.rootJobId)
                    }
                }

                is ActivityEventView.ScanCompleted -> {
                    scansById.remove(event.rootJobId)
                }

                else -> {
                    Unit
                }
            }
        }
    }
    // Most-recent active scan per library for the sidebar line.
    val scans = scansById.values
        .filter { it.state == ScanStateView.Running }
        .groupBy { it.libraryId }
        .values
        .map { perLib -> perLib.maxBy { it.startedAt } }
        .sortedByDescending { it.startedAt }

    Div({
        style {
            marginTop(14.px)
            paddingTop(12.px)
            property("border-top", "1px solid var(--bs-border-color)")
        }
    }) {
        Div({
            classes("d-flex", "align-items-center", "justify-content-between")
            style { marginBottom(8.px) }
        }) {
            Div({
                classes("text-uppercase", "fw-bold")
                style {
                    fontSize(10.px)
                    letterSpacing(1.4.px)
                    opacity(0.55)
                }
            }) { Text("Activity") }
            A(attrs = {
                classes("d-inline-flex", "align-items-center")
                style {
                    property("color", "inherit")
                    property("text-decoration", "none")
                    property("cursor", "pointer")
                    fontSize(10.px)
                    opacity(0.55)
                    property("text-transform", "uppercase")
                    fontWeight(700)
                    letterSpacing(1.px)
                    gap(2.px)
                }
                onClick { router.navigate("/settings/activity") }
            }) {
                Text("View")
                I({
                    classes("bi", "bi-chevron-right")
                    style {
                        fontSize(9.px)
                        property("margin-left", "2px")
                    }
                })
            }
        }
        if (scans.isEmpty()) {
            Div({
                style {
                    padding(8.px, 10.px)
                    borderRadius(8.px)
                    property("border", "1px dashed var(--bs-border-color)")
                    fontSize(11.px)
                    opacity(0.55)
                    property("display", "flex")
                    property("align-items", "center")
                    gap(8.px)
                }
            }) {
                Span({
                    style {
                        width(6.px)
                        height(6.px)
                        borderRadius(50.percent)
                        backgroundColor(rgba(255, 255, 255, 0.2))
                    }
                })
                Text("No scans running")
            }
        } else {
            Div({
                classes("d-flex", "flex-column")
                style { gap(6.px) }
            }) {
                scans.forEach { ActivityScanLine(it) { router.navigate("/settings/activity") } }
            }
        }
    }
}

@Composable
private fun ActivityScanLine(
    scan: ScanSummaryView,
    onClick: () -> Unit,
) {
    val running = scan.state == ScanStateView.Running
    val total = scan.totalDescendants
    val done = scan.doneCount + scan.failedCount + scan.cancelledCount
    val pct = if (total > 0) (done.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0) else 0.0
    val knowsTotal = scan.discoveryComplete && total > 0
    val finishing = running && knowsTotal && done >= total

    Div({
        classes("as-activity-sidebar-line")
        onClick { onClick() }
    }) {
        Div({
            classes("d-flex", "align-items-center")
            style {
                gap(8.px)
                marginBottom(6.px)
            }
        }) {
            I({
                classes("bi", "bi-arrow-repeat", "as-spin")
                style {
                    property("color", "var(--bs-primary)")
                    fontSize(11.px)
                    flexShrink(0)
                }
            })
            Div({
                style {
                    property("flex", "1")
                    property("min-width", "0")
                }
            }) {
                Div({
                    classes("text-truncate")
                    style {
                        fontSize(11.px)
                        fontWeight(600)
                    }
                }) {
                    Text("Scanning ${scan.libraryName ?: scan.libraryId?.value ?: "library"}")
                }
                Div({
                    classes("text-truncate")
                    style {
                        fontSize(10.px)
                        opacity(0.55)
                        marginTop(1.px)
                    }
                }) {
                    val text = when {
                        !knowsTotal -> "discovering files…"
                        finishing -> "finishing up…"
                        else -> "$done / $total"
                    }
                    Text(text)
                }
            }
        }
        if (knowsTotal && !finishing) {
            Div({ classes("as-activity-progress-thin") }) {
                Div({ style { width(pct.percent) } })
            }
        } else {
            Div({ classes("as-activity-progress-shimmer") }) { Div { } }
        }
    }
}

@Composable
private fun ServerPanel(serverUrl: String?) {
    val client = LocalAnyStreamClient.current
    var fillPercent by remember { mutableStateOf(0.0) }
    val shortServerUrl = remember(serverUrl) {
        serverUrl
            ?.removePrefix("https://")
            ?.removePrefix("http://") ?: "disconnected"
    }
    val stats by produceState("—") {
        while (true) {
            val stats = runCatching { client.admin.getServerStats() }.getOrNull()
            if (stats == null) {
                delay(10.seconds)
                break
            }

            val total = stats.storage.totalBytes
            val used = (total - stats.storage.availableBytes).coerceAtLeast(0L)
            fillPercent = if (total > 0L) {
                (used.toDouble() / total.toDouble() * 100.0).coerceIn(0.0, 100.0)
            } else {
                0.0
            }

            value = if (total > 0L) {
                "${formatStorage(used)} / ${formatStorage(total)}"
            } else {
                "—"
            }

            delay(10.seconds)
        }
    }

    Div(
        {
            classes("border-top")
            style {
                paddingTop(16.px)
                paddingBottom(16.px)
                paddingLeft(20.px)
                paddingRight(20.px)
            }
        },
    ) {
        Div(
            {
                classes("text-uppercase", "fw-bold")
                style {
                    fontSize(10.px)
                    letterSpacing(1.4.px)
                    opacity(0.55)
                    marginBottom(10.px)
                }
            },
        ) { Text("Server") }

        Div(
            {
                classes("d-flex", "align-items-center", "gap-2")
                style { marginBottom(10.px) }
            },
        ) {
            Div(
                {
                    style {
                        width(8.px)
                        height(8.px)
                        borderRadius(50.percent)
                        backgroundColor(Color("#7cf2a0"))
                        property("box-shadow", "0 0 8px #7cf2a0")
                    }
                },
            )
            Div(
                {
                    classes("text-truncate")
                    style { fontSize(12.px) }
                },
            ) {
                Text(shortServerUrl)
            }
        }

        Div(
            {
                style {
                    fontSize(11.px)
                    opacity(0.7)
                    lineHeight("1.5")
                }
            },
        ) {
            Div({ classes("d-flex", "justify-content-between") }) {
                Span { Text("Storage") }
                Span {
                    Text(stats)
                }
            }
            Div(
                {
                    style {
                        height(3.px)
                        backgroundColor(rgba(255, 255, 255, 0.08))
                        borderRadius(2.px)
                        marginTop(6.px)
                        marginBottom(6.px)
                        overflow("hidden")
                    }
                },
            ) {
                Div(
                    {
                        style {
                            width(fillPercent.percent)
                            height(100.percent)
                            background("var(--bs-primary)")
                            borderRadius(2.px)
                        }
                    },
                )
            }
            Div({ classes("d-flex", "justify-content-between") }) {
                // Span { Text("2 downloading") }
                // Span { Text("3 queued") }
            }
        }

        ActivitySidebarBlock()
    }
}

private fun formatStorage(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    val rounded = when {
        value >= 100 -> value.toInt().toString()
        value >= 10 -> ((value * 10).toInt() / 10.0).toString()
        else -> ((value * 10).toInt() / 10.0).toString()
    }
    return "$rounded ${units[unitIndex]}"
}

@Composable
private fun ProfileRow(
    displayName: String?,
    expanded: Boolean,
) {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val authMutex = remember { Mutex() }
    var menuVisible by remember { mutableStateOf(false) }
    var anchor by remember { mutableStateOf<HTMLElement?>(null) }

    Div(
        {
            classes("border-top", "d-flex", "align-items-center", "gap-2")
            style {
                paddingTop(12.px)
                paddingBottom(12.px)
                paddingLeft(if (expanded) 20.px else 16.px)
                paddingRight(12.px)
                cursor("pointer")
            }
            onClick { menuVisible = !menuVisible }
        },
    ) {
        DisposableEffect(Unit) {
            anchor = scopeElement
            onDispose { anchor = null }
        }
        Avatar(displayName, size = 32)
        if (expanded) {
            Div(
                {
                    classes("flex-grow-1", "overflow-hidden")
                },
            ) {
                Div(
                    {
                        classes("text-truncate")
                        style {
                            fontSize(13.px)
                            fontWeight(600)
                        }
                    },
                ) { Text(displayName ?: "Guest") }
                Div(
                    {
                        style {
                            fontSize(11.px)
                            opacity(0.55)
                        }
                    },
                ) { Text("Owner") }
            }
            I(
                {
                    classes("bi", "bi-chevron-right")
                    style {
                        fontSize(12.px)
                        opacity(0.55)
                    }
                },
            )
        }
    }

    if (menuVisible) {
        anchor?.let { element ->
            ProfileMenu(
                element = element,
                onLogout = {
                    scope.launch {
                        if (client.user.isAuthenticated()) {
                            return@launch
                        }
                        authMutex.withLock {
                            client.user.logout()
                        }
                    }
                },
                onClose = { menuVisible = false },
            )
        }
    }
}

@Composable
private fun ProfileMenu(
    element: HTMLElement,
    onLogout: () -> Unit,
    onClose: () -> Unit,
) {
    val router = Router.current
    PopperElement(
        element,
        popperOptions(placement = "right-end"),
        attrs = { style { property("z-index", 100) } },
    ) { popper ->
        Div(
            {
                classes(
                    "d-flex",
                    "flex-column",
                    "bg-dark",
                    "rounded",
                    "shadow",
                    "animate-popup",
                    "p-2",
                )
                style { minWidth(180.px) }
            },
        ) {
            var clickMask by remember { mutableStateOf<ExternalClickMask?>(null) }
            DisposableEffect(Unit) {
                clickMask = ExternalClickMask(scopeElement) { remove ->
                    onClose()
                    remove()
                }
                clickMask?.attachListener()
                onDispose {
                    clickMask?.dispose()
                    clickMask = null
                }
            }
            A(
                null,
                {
                    classes("nav-link", "fs-6")
                    onClick {
                        router.navigate("/settings/server")
                        onClose()
                    }
                },
            ) {
                I({ classes("bi", "bi-gear", "me-2") })
                Text("Settings")
            }
            A(
                "https://docs.anystream.dev",
                {
                    classes("nav-link", "fs-6")
                    target(ATarget.Blank)
                },
            ) {
                I({ classes("bi", "bi-book", "me-2") })
                Text("Documentation")
            }
            A(
                null,
                {
                    classes("nav-link", "fs-6")
                    onClick {
                        onLogout()
                        onClose()
                    }
                },
            ) {
                I({ classes("bi", "bi-box-arrow-right", "me-2") })
                Text("Logout")
            }
            LaunchedEffect(Unit) { popper.update() }
        }
    }
}
