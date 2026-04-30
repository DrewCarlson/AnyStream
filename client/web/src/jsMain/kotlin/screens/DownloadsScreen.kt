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
package anystream.screens

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.components.ContextMenuItem
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.EmptyStateKind
import anystream.components.FullSizeCenteredLoader
import anystream.components.rememberContextMenuState
import anystream.libs.*
import anystream.models.Permission
import anystream.models.api.ServerStats
import anystream.util.ExternalClickMask
import app.softwork.routingcompose.Router
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*
import org.w3c.dom.HTMLElement
import qbittorrent.models.Torrent
import kotlin.math.roundToInt

@Composable
fun DownloadsScreen() {
    val client = LocalAnyStreamClient.current
    val scope = rememberCoroutineScope()
    val permissions by remember {
        client.user.permissions
    }.collectAsState(client.user.userPermissions())
    val canViewServerStats = Permission.check(
        Permission.ConfigureSystem,
        permissions.orEmpty(),
    )

    // null while the initial fetch is in flight; empty list means "no torrents".
    val torrents by remember {
        client.torrents
            .torrentListChanges()
            .debounce(2000)
            .mapLatest<Any?, List<Torrent>?> { client.torrents.getTorrents() }
            .onStart { emit(client.torrents.getTorrents()) }
    }.collectAsState(null)

    val serverStats by produceState<ServerStats?>(null, canViewServerStats) {
        if (!canViewServerStats) return@produceState
        runCatching { client.admin.getServerStats() }.getOrNull()?.let { value = it }
    }

    Div({
        classes("overflow-auto")
        style {
            paddingTop(16.px)
            paddingBottom(60.px)
            paddingLeft(32.px)
            paddingRight(32.px)
        }
    }) {
        RequestsHeader()

        when {
            torrents == null -> FullSizeCenteredLoader()

            torrents!!.isEmpty() -> RequestsEmpty()

            else -> RequestsContent(
                torrents = torrents!!,
                serverStats = serverStats,
                scope = scope,
            )
        }
    }
}

@Composable
private fun RequestsHeader() {
    Div({
        classes("d-flex", "align-items-baseline", "justify-content-between", "flex-wrap")
        style {
            marginBottom(28.px)
            property("gap", "16px")
        }
    }) {
        Div {
            H1({
                style {
                    margin(0.px)
                    fontSize(44.px)
                    letterSpacing((-1.1).px)
                    fontWeight(700)
                }
            }) { Text("Requests") }
            Div({
                style {
                    opacity(0.55)
                    fontSize(13.px)
                    marginTop(4.px)
                }
            }) { Text("Missing media your server is tracking down.") }
        }
        // TODO: wire up once a "request new media" backend exists.
        Button(attrs = {
            classes("as-btn-primary", "d-inline-flex", "align-items-center")
            attr("disabled", "true")
            attr("title", "Requesting new media is not available yet")
            style { property("gap", "8px") }
        }) {
            I({ classes("bi", "bi-plus-lg") })
            Text("New request")
        }
    }
}

@Composable
private fun RequestsContent(
    torrents: List<Torrent>,
    serverStats: ServerStats?,
    scope: CoroutineScope,
) {
    val active = torrents.filter { it.requestStatus().group == RequestGroup.ACTIVE }
    val queued = torrents.filter { it.requestStatus().group == RequestGroup.QUEUED }
    val done = torrents.filter { it.requestStatus().group == RequestGroup.COMPLETE }
    val totalDlSpeed = active.sumOf { it.dlspeed }
    val totalEta = active.maxOfOrNull { it.eta } ?: 0L

    AggregateStatGrid(
        activeCount = active.size,
        activeSpeed = totalDlSpeed,
        activeEta = totalEta,
        queuedCount = queued.size,
        serverStats = serverStats,
    )

    if (active.isNotEmpty() || queued.isNotEmpty()) {
        SectionLabel("Active")
        Div({
            classes("d-flex", "flex-column")
            style {
                property("gap", "10px")
                marginBottom(34.px)
            }
        }) {
            (active + queued).forEach { torrent ->
                RequestRow(torrent, scope)
            }
        }
    }

    if (done.isNotEmpty()) {
        SectionLabel("Recently added")
        Div({
            classes("d-flex", "flex-column")
            style { property("gap", "10px") }
        }) {
            done.forEach { torrent ->
                RequestRow(torrent, scope)
            }
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Div({
        classes("as-requests-section-label")
    }) { Text(text) }
}

@Composable
private fun AggregateStatGrid(
    activeCount: Int,
    activeSpeed: Long,
    activeEta: Long,
    queuedCount: Int,
    serverStats: ServerStats?,
) {
    Div({ classes("as-requests-stat-grid") }) {
        StatCard(
            label = "Active downloads",
            value = activeCount.toString(),
            sub = if (activeCount > 0) {
                buildString {
                    append(formatBytesPerSecond(activeSpeed))
                    if (activeEta > 0) {
                        append(" · ")
                        append(formatEta(activeEta))
                        append(" left")
                    }
                }
            } else {
                "no active transfers"
            },
        )
        StatCard(
            label = "Queued",
            value = queuedCount.toString(),
            sub = if (queuedCount > 0) "waiting for slot" else "queue clear",
        )
        // Not yet tracked server-side.
        StatCard(
            label = "This week",
            value = "—",
            sub = "history not yet tracked",
        )
        StatCard(
            label = "Free space",
            value = serverStats
                ?.storage
                ?.availableBytes
                ?.takeIf { it > 0 }
                ?.let(::formatBytes)
                ?: "—",
            sub = serverStats
                ?.storage
                ?.totalBytes
                ?.takeIf { it > 0 }
                ?.let { "of ${formatBytes(it)} total" }
                ?: "stats unavailable",
        )
    }
}

@Composable
private fun StatCard(
    label: String,
    value: String,
    sub: String,
) {
    Div({ classes("as-requests-stat-card") }) {
        Div({ classes("as-requests-stat-label") }) { Text(label) }
        Div({ classes("as-requests-stat-value") }) { Text(value) }
        Div({ classes("as-requests-stat-sub") }) { Text(sub) }
    }
}

@Composable
private fun RequestRow(
    torrent: Torrent,
    scope: CoroutineScope,
) {
    val client = LocalAnyStreamClient.current
    val status = remember(torrent.state) { torrent.requestStatus() }
    val progressPercent = (torrent.progress.toDouble() * 100.0).coerceIn(0.0, 100.0)
    val isDownloading = status.group == RequestGroup.ACTIVE && torrent.state == Torrent.State.DOWNLOADING
    val menu = rememberContextMenuState()
    var moreButtonRef by remember { mutableStateOf<HTMLElement?>(null) }

    fun buildItems(): List<ContextMenuItem> =
        buildList {
            add(ContextMenuItem.header(torrent.name))
            if (status.group == RequestGroup.COMPLETE) {
                add(ContextMenuItem.action("Play now", icon = "bi-play", shortcut = "↵"))
                add(ContextMenuItem.action("Open in library", icon = "bi-arrow-right"))
            }
            if (isDownloading) {
                add(
                    ContextMenuItem.action("Pause download", icon = "bi-pause", shortcut = "Space") {
                        scope.launch { client.torrents.pauseTorrent(torrent.hash) }
                    },
                )
                add(ContextMenuItem.action("Boost priority", icon = "bi-stars"))
            }
            if (status.group == RequestGroup.ACTIVE || status.group == RequestGroup.QUEUED) {
                if (status.group == RequestGroup.QUEUED || torrent.state == Torrent.State.STOPPED_DL) {
                    add(
                        ContextMenuItem.action("Resume", icon = "bi-play-fill") {
                            scope.launch { client.torrents.resumeTorrent(torrent.hash) }
                        },
                    )
                }
                add(ContextMenuItem.action("Move to top of queue", icon = "bi-arrow-up-short"))
            }
            if (status.label == "Searching") {
                add(ContextMenuItem.action("Force re-search", icon = "bi-arrow-clockwise"))
            }
            add(ContextMenuItem.divider)
            add(ContextMenuItem.action("Change quality profile…", icon = "bi-sliders"))
            add(ContextMenuItem.action("Copy magnet link", icon = "bi-link-45deg", shortcut = "⌘C"))
            add(ContextMenuItem.divider)
            val cancelLabel = if (status.group == RequestGroup.COMPLETE) {
                "Remove from history"
            } else {
                "Cancel request"
            }
            add(
                ContextMenuItem.action(
                    label = cancelLabel,
                    icon = "bi-x-lg",
                    shortcut = "⌫",
                    danger = true,
                ) {
                    scope.launch { client.torrents.deleteTorrent(torrent.hash) }
                },
            )
        }

    Div({
        classes("as-requests-row")
        if (menu.isOpen) classes("menu-open")
        onContextMenu { event ->
            event.preventDefault()
            menu.openAt(event.clientX, event.clientY, buildItems())
        }
    }) {
        Div({ classes("as-requests-poster-placeholder") }) {
            I({ classes("bi", "bi-film") })
        }

        Div({ classes("as-requests-row-main") }) {
            Div({
                classes("d-flex", "align-items-center", "flex-wrap")
                style { property("gap", "10px") }
            }) {
                Div({ classes("as-requests-row-title") }) { Text(torrent.name) }
                Span({ classes("as-requests-pill") }) { Text(torrent.category.ifBlank { "torrent" }) }
                Span({
                    classes("as-requests-status")
                    style { property("color", status.toneColor) }
                }) {
                    I({ classes("bi", status.icon) })
                    Span({ classes("ms-1") }) { Text(status.label) }
                }
            }
            Div({ classes("as-requests-row-meta") }) {
                MetaChip("Requested by —")
                MetaChip(formatBytes(torrent.size))
                if (torrent.dlspeed > 0) MetaChip(formatBytesPerSecond(torrent.dlspeed))
                if (isDownloading && torrent.eta > 0) MetaChip("${formatEta(torrent.eta)} left")
                if (torrent.state == Torrent.State.STALLED_DL) MetaChip("stalled")
            }
            if (isDownloading) {
                Div({ classes("as-requests-progress") }) {
                    Div({
                        classes("as-requests-progress-bar")
                        style { width(progressPercent.percent) }
                    })
                }
            }
        }

        Div({
            classes("d-flex")
            style { property("gap", "4px") }
        }) {
            if (isDownloading) {
                A(attrs = {
                    classes("as-iconbtn")
                    attr("title", "Pause")
                    onClick { event ->
                        event.stopPropagation()
                        scope.launch { client.torrents.pauseTorrent(torrent.hash) }
                    }
                }) { I({ classes("bi", "bi-pause-fill") }) }
            } else if (status.group == RequestGroup.QUEUED || torrent.state == Torrent.State.STOPPED_DL) {
                A(attrs = {
                    classes("as-iconbtn")
                    attr("title", "Resume")
                    onClick { event ->
                        event.stopPropagation()
                        scope.launch { client.torrents.resumeTorrent(torrent.hash) }
                    }
                }) { I({ classes("bi", "bi-play-fill") }) }
            }
            A(attrs = {
                classes("as-iconbtn")
                attr("title", "More actions")
                ref { element ->
                    moreButtonRef = element
                    onDispose { moreButtonRef = null }
                }
                onClick { event ->
                    event.stopPropagation()
                    moreButtonRef?.let { el -> menu.openFrom(el, buildItems()) }
                }
            }) { I({ classes("bi", "bi-three-dots") }) }
        }

        menu.Render()
    }
}

@Composable
private fun MetaChip(text: String) {
    Span { Text(text) }
}

@Composable
private fun RequestsEmpty() {
    val router = Router.current
    EmptyState(
        kind = EmptyStateKind.REQUESTS,
        title = "Nothing in the queue.",
        body = "Ask AnyStream to find a movie or show that isn't in your library yet. " +
            "When it's ready we'll download it and drop you a notification.",
        primary = EmptyAction(
            label = "Search to request",
            icon = "bi-search",
            onClick = { router.navigate("/search") },
        ),
    ) {
        Div({ classes("as-empty-howto") }) {
            Div({ classes("as-empty-howto-eyebrow") }) { Text("How it works") }
            Div({ classes("as-empty-howto-list") }) {
                HowToStep("bi-search", "Search or type a title.")
                HowToStep("bi-cloud-arrow-down", "AnyStream fetches it in the background.")
                HowToStep("bi-bell", "We notify you when it's ready to watch.")
            }
        }
    }
}

@Composable
private fun HowToStep(
    icon: String,
    text: String,
) {
    Div({ classes("as-empty-howto-step") }) {
        Div({ classes("as-empty-howto-icon") }) { I({ classes("bi", icon) }) }
        Div({
            style {
                fontSize(13.px)
                opacity(0.85)
            }
        }) { Text(text) }
    }
}

private enum class RequestGroup { ACTIVE, QUEUED, COMPLETE, OTHER }

private data class RequestStatus(
    val group: RequestGroup,
    val label: String,
    val icon: String,
    val toneColor: String,
)

private fun Torrent.requestStatus(): RequestStatus =
    when (state) {
        Torrent.State.DOWNLOADING,
        Torrent.State.FORCED_DL,
        Torrent.State.CHECKING_DL,
        Torrent.State.CHECKING_RESUME_DATA,
        -> RequestStatus(RequestGroup.ACTIVE, "Downloading", "bi-cloud-arrow-down", "var(--bs-primary)")

        Torrent.State.META_DL,
        Torrent.State.FORCED_META_DL,
        Torrent.State.STALLED_DL,
        -> RequestStatus(RequestGroup.ACTIVE, "Searching", "bi-search", "#ffb347")

        Torrent.State.QUEUED_DL,
        Torrent.State.QUEUED_UP,
        Torrent.State.STOPPED_DL,
        -> RequestStatus(RequestGroup.QUEUED, "Queued", "bi-clock", "rgba(255,255,255,0.55)")

        Torrent.State.UPLOADING,
        Torrent.State.STOPPED_UP,
        Torrent.State.STALLED_UP,
        Torrent.State.FORCED_UP,
        Torrent.State.CHECKING_UP,
        -> RequestStatus(RequestGroup.COMPLETE, "Added", "bi-check-lg", "#7cf2a0")

        Torrent.State.MOVING -> RequestStatus(
            RequestGroup.ACTIVE,
            "Importing",
            "bi-box-arrow-in-down",
            "var(--bs-primary)",
        )

        Torrent.State.ERROR,
        Torrent.State.MISSING_FILES,
        -> RequestStatus(RequestGroup.OTHER, "Error", "bi-exclamation-triangle", "#ff6b6b")

        Torrent.State.UNKNOWN -> RequestStatus(
            RequestGroup.OTHER,
            "Unknown",
            "bi-question-circle",
            "rgba(255,255,255,0.55)",
        )
    }

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 B"
    val units = listOf("B", "KB", "MB", "GB", "TB", "PB")
    var value = bytes.toDouble()
    var unitIndex = 0
    while (value >= 1024.0 && unitIndex < units.lastIndex) {
        value /= 1024.0
        unitIndex++
    }
    val rounded = when {
        value >= 100 -> value.roundToInt().toString()
        value >= 10 -> ((value * 10).roundToInt() / 10.0).toString()
        else -> ((value * 100).roundToInt() / 100.0).toString()
    }
    return "$rounded ${units[unitIndex]}"
}

private fun formatBytesPerSecond(bytesPerSec: Long): String {
    if (bytesPerSec <= 0L) return "0 B/s"
    return "${formatBytes(bytesPerSec)}/s"
}

private fun formatEta(seconds: Long): String {
    if (seconds <= 0L || seconds >= 8_640_000L) return "—"
    val hours = seconds / 3600
    val minutes = (seconds % 3600) / 60
    return when {
        hours > 0 -> "${hours}h ${minutes}m"
        minutes > 0 -> "${minutes}m"
        else -> "${seconds}s"
    }
}
