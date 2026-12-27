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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.Dialog
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.components.activity.BiIcon
import anystream.components.activity.toFinishedTime
import anystream.models.Permission
import anystream.models.PlaybackSessionId
import anystream.models.api.MAX_SESSION_MESSAGE
import anystream.presentation.core.LastLoaded
import anystream.presentation.server.OverviewText
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingDetailsModel
import anystream.presentation.server.PlayingDetailsPresenter
import anystream.presentation.server.PlayingDetailsProps
import anystream.presentation.server.PlayingGraph
import anystream.presentation.server.PlayingSession
import anystream.presentation.server.PlayingText
import anystream.presentation.server.networkName
import anystream.presentation.server.peopleTogether
import anystream.presentation.server.positionLabel
import anystream.presentation.server.reasonHeading
import anystream.presentation.server.rememberNow
import anystream.presentation.server.rememberPosition
import anystream.presentation.server.startedAgo
import anystream.presentation.server.timeLeft
import anystream.presentation.server.userName
import anystream.presentation.statistics.toClock
import anystream.screens.settings.navigateTo
import anystream.screens.settings.overview.BackLink
import anystream.screens.settings.overviewAddress
import anystream.screens.settings.playingAddress
import anystream.screens.settings.settingsAddress
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.DDescription
import org.jetbrains.compose.web.dom.DList
import org.jetbrains.compose.web.dom.DTerm
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H1
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextInput
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.HTMLElement
import kotlin.random.Random
import kotlin.time.Clock

private const val REMOTE_LIMIT = "streaming.remote_max_mbps"

/** The steps between two values are a few seconds, with Shift it is about a minute. */
private const val LARGE_STEP = 12

/** Everything about one stream, and what can be done with it. */
@Composable
fun PlayingDetails(sessionId: PlaybackSessionId) {
    val client = LocalAnyStreamClient.current
    val router = Router.current
    val toaster = LocalToaster.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canChangeUsers = Permission.check(Permission.Global, permissions.orEmpty())
    val model = remember(client) { PlayingDetailsPresenter(client) }.model(
        PlayingDetailsProps(
            sessionId = sessionId,
            lastLoaded = remember(sessionId) { LastLoaded() },
            onPlayingClicked = { router.navigateTo(playingAddress(it.value)) },
            onRemoteLimitClicked = { router.navigateTo(settingsAddress("network", REMOTE_LIMIT)) },
            onUserLimitClicked = if (canChangeUsers) ({ router.navigateTo(settingsAddress("users")) }) else null,
        ),
    )
    val message = model.feedback.message
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        toaster.show(message, if (model.feedback.isError) ToastLevel.Error else ToastLevel.Success)
        model.feedback.onShown()
    }
    BackLink(overviewAddress(), OverviewText.TITLE)
    val session = model.session
    when {
        model.hasEnded -> EmptyState(
            icon = "bi-stop-circle",
            title = PlayingText.ENDED,
            body = session?.let { "${it.title} for ${it.userName}" },
        )

        session != null -> Details(model, session)

        model.hasFailed -> ErrorBar(PlayingText.FAILED, model.onRetry)

        else -> LoadingText()
    }
}

@Composable
private fun Details(
    model: PlayingDetailsModel,
    session: PlayingSession,
) {
    PlayingHeader(model, session)
    session.reasonHeading?.let { heading ->
        Div({ classes("as-playing-reason") }) {
            BiIcon(session.methodIcon)
            Div {
                Div({ classes("as-setting-label") }) { Text(heading) }
                session.reason?.let { P { Text(it) } }
                model.onChangeLimit?.let { onChange ->
                    Button({
                        classes("as-playing-link")
                        type(ButtonType.Button)
                        onClick { onChange() }
                    }) { Text(PlayingText.CHANGE_LIMIT) }
                }
            }
        }
    }
    Div({ classes("as-playing-panels") }) {
        model.bandwidth?.let { GraphPanel(PlayingText.BANDWIDTH, it, isSpeed = false) }
        model.speed?.let { GraphPanel(PlayingText.SPEED, it, isSpeed = true) }
        if (session.details.isNotEmpty()) Panel(PlayingText.DETAILS) { TechnicalDetails(session.details) }
        Panel(PlayingText.CONNECTION) { Connection(session) }
        if (model.others.isNotEmpty()) Panel(PlayingText.TOGETHER) { Others(model.others) }
    }
}

@Composable
private fun PlayingHeader(
    model: PlayingDetailsModel,
    session: PlayingSession,
) {
    val position = rememberPosition(session)
    var dialog by remember(session.id) { mutableStateOf<PlayingDialog?>(null) }
    Div({ classes("as-playing-header") }) {
        PlayingArtwork(session)
        Div({ classes("as-playing-about") }) {
            H1 { Text(session.title) }
            session.subtitle?.let { P({ classes("as-playing-quiet") }) { Text(it) } }
            Div({ classes("as-playing-user") }) {
                PlayingAvatars(session)
                Span { Text(session.peopleTogether) }
            }
            PlayingBar(session, position)
            Div({ classes("as-playing-times") }) {
                Span { Text(session.positionLabel(position)) }
                if (!session.isPaused) session.timeLeft(position)?.let { Span { Text("Ends at ${(Clock.System.now() + it).toClock()}") } }
            }
            Div({ classes("as-playing-actions") }) {
                if (session.canControl) {
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Button)
                        // Really turned off, it would lose the focus each time.
                        if (model.isBusy) attr("aria-disabled", "true")
                        onClick {
                            when {
                                model.isBusy -> Unit
                                session.isPaused -> model.onResume()
                                else -> model.onPause()
                            }
                        }
                    }) {
                        BiIcon(if (session.isPaused) "bi-play-fill" else "bi-pause-fill")
                        Text(if (session.isPaused) PlayingText.RESUME else PlayingText.PAUSE)
                    }
                    ActionButton("bi-chat-left-text", PlayingText.MESSAGE, model.isBusy) { dialog = PlayingDialog.MESSAGE }
                }
                ActionButton("bi-stop-fill", PlayingText.STOP, model.isBusy, isDangerous = true) { dialog = PlayingDialog.STOP }
            }
            if (!session.canControl) P({ classes("as-setting-hint") }) { Text(PlayingText.NOT_CONTROLLED) }
        }
    }
    when (dialog) {
        PlayingDialog.MESSAGE -> MessageDialog(session, model.onSendMessage, onClose = { dialog = null })
        PlayingDialog.STOP -> StopDialog(session, model.onStop, onClose = { dialog = null })
        null -> Unit
    }
}

private enum class PlayingDialog { MESSAGE, STOP }

@Composable
private fun ActionButton(
    icon: String,
    label: String,
    isBusy: Boolean,
    isDangerous: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary")
        if (isDangerous) classes("text-danger")
        type(ButtonType.Button)
        attr("aria-haspopup", "dialog")
        if (isBusy) disabled()
        onClick { onClick() }
    }) {
        BiIcon(icon)
        Text(label)
    }
}

@Composable
private fun MessageDialog(
    session: PlayingSession,
    onSend: (String) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    Dialog("Message to ${session.userName}", onClose) {
        P({ classes("as-setting-hint") }) { Text(PlayingText.MESSAGE_HINT) }
        Div({ classes("as-chips", "mb-3") }) {
            PlayingText.SUGGESTIONS.forEach { suggestion ->
                Button({
                    classes("as-chip")
                    type(ButtonType.Button)
                    onClick { text = suggestion }
                }) { Span { Text(suggestion) } }
            }
        }
        DialogForm("Message", text, { text = it }, "Send", canSubmit = text.isNotBlank(), onClose) { onSend(text) }
    }
}

@Composable
private fun StopDialog(
    session: PlayingSession,
    onStop: (String?) -> Unit,
    onClose: () -> Unit,
) {
    var text by remember { mutableStateOf("") }
    Dialog("Stop ${session.title}?", onClose) {
        P({ classes("as-setting-hint") }) { Text("Playback stops for ${session.userName}. They can start it again.") }
        // Other players couldn't show it.
        val label = if (session.canControl) PlayingText.STOP_MESSAGE else null
        DialogForm(label, text, { text = it }, PlayingText.STOP, canSubmit = true, onClose) { onStop(text.ifBlank { null }) }
    }
}

/** @param label null without a text field. */
@Composable
private fun DialogForm(
    label: String?,
    text: String,
    onTextChange: (String) -> Unit,
    submitLabel: String,
    canSubmit: Boolean,
    onClose: () -> Unit,
    onSubmit: () -> Unit,
) {
    Form(attrs = {
        addEventListener("submit") {
            it.preventDefault()
            if (canSubmit) {
                onClose()
                onSubmit()
            }
        }
    }) {
        if (label != null) {
            Label(null, { classes("as-dialog-field") }) {
                Text(label)
                TextInput(text) {
                    classes("form-control")
                    maxLength(MAX_SESSION_MESSAGE)
                    attr("autocomplete", "off")
                    onInput { onTextChange(it.value) }
                }
            }
        }
        Div({ classes("as-dialog-actions") }) {
            Button({
                classes("as-btn-secondary")
                type(ButtonType.Button)
                onClick { onClose() }
            }) { Text("Cancel") }
            Button({
                classes("as-btn-primary")
                type(ButtonType.Submit)
                if (!canSubmit) disabled()
            }) { Text(submitLabel) }
        }
    }
}

@Composable
private fun Panel(
    title: String,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    val titleId = remember { "playing-${Random.nextInt(Int.MAX_VALUE)}" }
    Section({
        classes("as-playing-panel")
        attr("aria-labelledby", titleId)
    }) {
        Div({ classes("as-playing-panel-header") }) {
            H3({ id(titleId) }) { Text(title) }
            actions()
        }
        content()
    }
}

@Composable
private fun TechnicalDetails(details: List<PlayingDetail>) {
    Table({ classes("as-playing-table") }) {
        Thead {
            Tr {
                Td()
                Th({ attr("scope", "col") }) { Text("Original") }
                Th({ attr("scope", "col") }) { Text("Sent") }
            }
        }
        Tbody {
            details.forEach { detail ->
                Tr {
                    Th({ attr("scope", "row") }) { Text(detail.label) }
                    Td { Text(detail.original ?: "–") }
                    if (detail.sent != null && detail.sent == detail.original) {
                        Td({ classes("as-playing-quiet") }) { Text(PlayingText.UNCHANGED) }
                    } else {
                        Td { Text(detail.sent ?: "–") }
                    }
                }
            }
        }
    }
}

@Composable
private fun Connection(session: PlayingSession) {
    val now = rememberNow()
    val rows = listOfNotNull(
        session.device?.let { "Device" to it },
        session.app?.takeIf { it != session.device }?.let { "App" to it },
        session.networkName?.let { "Network" to it },
        session.startedAt?.let { "Started" to "${it.toFinishedTime()}, ${startedAgo(it, now)}" },
        session.transcoder?.let { "Transcoder" to it },
    )
    DList({ classes("as-playing-facts") }) {
        rows.forEach { (label, value) ->
            Div {
                DTerm { Text(label) }
                DDescription {
                    Text(value)
                    if (label == "Transcoder") session.transcoderSteps?.let { Div({ classes("as-playing-quiet") }) { Text(it) } }
                }
            }
        }
    }
}

@Composable
private fun Others(others: List<PlayingSession>) {
    Ul({ classes("list-unstyled", "as-playing-others") }) {
        others.forEach { session ->
            Li {
                CardLink(playingAddress(session.id.value), {}) {
                    Span { Text(listOfNotNull(session.userName, session.device).joinToString(" · ")) }
                    BiIcon("bi-chevron-right")
                }
            }
        }
    }
}

@Composable
private fun GraphPanel(
    title: String,
    graph: PlayingGraph,
    isSpeed: Boolean,
) {
    var isTable by remember { mutableStateOf(false) }
    Panel(
        title = title,
        actions = {
            graph.latest?.let { Span({ classes("as-playing-latest") }) { Text(it) } }
            Button({
                classes("as-playing-link")
                type(ButtonType.Button)
                attr("aria-label", if (isTable) "Show $title as chart" else "Show $title as table")
                onClick { isTable = !isTable }
            }) { Text(if (isTable) "Show as chart" else "Show as table") }
        },
    ) {
        if (graph.isTooSlow) P({ classes("as-text-warning", "as-playing-slow") }) { Text(PlayingText.TOO_SLOW) }
        if (isTable) GraphTable(graph, if (isSpeed) "Speed" else PlayingText.BANDWIDTH) else GraphPlot(title, graph, isSpeed)
    }
}

@Composable
private fun GraphTable(
    graph: PlayingGraph,
    valueTitle: String,
) {
    Table({ classes("as-playing-table") }) {
        Thead {
            Tr {
                Th({ attr("scope", "col") }) { Text("Time") }
                Th({ attr("scope", "col") }) { Text(valueTitle) }
            }
        }
        Tbody {
            graph.rows.forEach { (time, value) ->
                Tr {
                    Td { Text(time) }
                    Td { Text(value) }
                }
            }
        }
    }
}

/** The arrow keys, or the pointer, choose one of the values. */
@Composable
private fun GraphPlot(
    title: String,
    graph: PlayingGraph,
    isSpeed: Boolean,
) {
    var chosen by remember { mutableStateOf<Int?>(null) }
    val index = chosen?.takeIf { it < graph.size }
    Div({ classes("as-playing-graph") }) {
        Div({
            classes("as-playing-axis")
            attr("aria-hidden", "true")
        }) {
            listOf(graph.topLabel, graph.middleLabel, "0").forEach { Span { Text(it) } }
        }
        Div({
            classes("as-playing-plot")
            if (isSpeed) classes("is-speed")
            attr("tabindex", "0")
            attr("role", "slider")
            attr("aria-label", title)
            attr("aria-valuemin", "0")
            attr("aria-valuemax", "${graph.size - 1}")
            attr("aria-valuenow", "${index ?: (graph.size - 1)}")
            attr("aria-valuetext", index?.let { "${graph.valueLabel(it)}, ${graph.timeLabel(it)}" } ?: graph.summary)
            onKeyDown { event ->
                if (event.ctrlKey || event.altKey || event.metaKey) return@onKeyDown
                val step = if (event.shiftKey) LARGE_STEP else 1
                val present = index ?: graph.size
                chosen = when (event.key) {
                    "ArrowLeft" -> maxOf(0, present - step)
                    "ArrowRight" -> minOf(graph.size - 1, present + step)
                    "Home" -> 0
                    "End" -> graph.size - 1
                    "Escape" -> null
                    else -> return@onKeyDown
                }
                event.preventDefault()
            }
            onBlur { chosen = null }
            addEventListener("pointermove") { event ->
                val box = (event.currentTarget as HTMLElement).getBoundingClientRect()
                val x = event.nativeEvent.asDynamic().clientX as Double
                if (box.width > 0) chosen = graph.indexAt(((x - box.left) / box.width).toFloat())
            }
            addEventListener("pointerleave") { chosen = null }
        }) {
            GraphLines(graph)
            graph.realTime?.let { height ->
                Span({
                    classes("as-playing-real-time")
                    attr("aria-hidden", "true")
                    style { property("top", ((1 - height) * 100).percent) }
                }) { Text(PlayingText.REAL_TIME) }
            }
            if (index != null) Crosshair(graph, index)
        }
        Div({
            classes("as-playing-graph-times")
            attr("aria-hidden", "true")
        }) {
            Span { Text("10 min ago") }
            Span { Text("Now") }
        }
    }
}

@Composable
private fun Crosshair(
    graph: PlayingGraph,
    index: Int,
) {
    val x = graph.x(index)
    Div({
        classes("as-playing-crosshair")
        attr("aria-hidden", "true")
        style { property("left", (x * 100).percent) }
    }) {
        graph.point(index)?.let { point -> Span({ style { property("bottom", (point.y * 100).percent) } }) }
        Div({
            classes("as-playing-tooltip")
            if (x > .5f) classes("is-left")
        }) {
            Div { Text(graph.valueLabel(index)) }
            Div({ classes("as-playing-quiet") }) { Text(graph.timeLabel(index)) }
        }
    }
}

@Composable
private fun GraphLines(graph: PlayingGraph) {
    Div({ classes("as-playing-lines") }) {
        DisposableEffect(graph) {
            // Only numbers are in it.
            scopeElement.innerHTML = graph.toSvg()
            onDispose { }
        }
    }
}

private fun PlayingGraph.toSvg(): String {
    val lines = lines.joinToString("") { points ->
        // One value alone would be invisible.
        val drawn = if (points.size == 1) listOf(points[0].copy(x = points[0].x - .004f), points[0]) else points
        val line = drawn.joinToString(" L") { "${it.x * 1000} ${(1 - it.y) * 100}" }
        """<path class="area" d="M$line L${drawn.last().x * 1000} 100 L${drawn.first().x * 1000} 100 Z"/><path class="line" d="M$line"/>"""
    }
    val reference = realTime?.let { """<path class="reference" d="M0 ${(1 - it) * 100} H1000"/>""" }.orEmpty()
    val grid = """<path class="grid" d="M0 0 H1000 M0 50 H1000 M0 100 H1000"/>"""
    return """<svg viewBox="0 0 1000 100" preserveAspectRatio="none" aria-hidden="true">$grid$lines$reference</svg>"""
}
