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
package anystream.ui.server

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Message
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import anystream.models.api.MAX_SESSION_MESSAGE
import anystream.models.api.SettingOption
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingDetailsModel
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
import anystream.presentation.settings.pages.FieldKind
import anystream.ui.components.ChoiceChip
import anystream.ui.components.EmptyState
import anystream.ui.components.PrimaryButton
import anystream.ui.components.ScreenHeader
import anystream.ui.forms.ButtonKind
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldError
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.LocalFormFrame
import anystream.ui.forms.OptionList
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.TextInput
import anystream.ui.forms.keyboard
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.arrowKeys
import anystream.ui.util.endTimeLabel
import anystream.ui.util.focusRing
import anystream.ui.util.keepsFocus
import anystream.ui.util.listWidth
import anystream.ui.util.rememberClockTime
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize

private val BandwidthColor = Color(0xFF338CED)
private val ReferenceColor = Color(0xFFB9BDC7)
private val POSTER_WIDTH = 140.dp
private val SMALL_POSTER_WIDTH = 88.dp
private val GRAPH_HEIGHT = 120.dp

/** From this width on two graphs are next to each other. */
private val TWO_COLUMNS_WIDTH = 600.dp

/** The steps between two values are a few seconds, with Shift it is about a minute. */
private const val LARGE_STEP = 12
private const val POSTER_RATIO = 1.5f

/** Everything about one stream, and what can be done with it. */
@Composable
internal fun PlayingDetailsScreen(
    model: PlayingDetailsModel,
    modifier: Modifier = Modifier,
) {
    val session = model.session
    if (model.hasEnded) {
        Column(modifier.fillMaxSize()) {
            ScreenHeader(PlayingText.TITLE, model.onBack, Modifier.listWidth())
            EmptyState(
                message = listOfNotNull(PlayingText.ENDED, session?.let { "${it.title} for ${it.userName}" }).joinToString("\n"),
                icon = Icons.Rounded.StopCircle,
                actionLabel = PlayingText.BACK,
                onAction = model.onBack,
            )
        }
        return
    }
    ServerSettings(PlayingText.TITLE, model.feedback, model.onBack, modifier) {
        when {
            session != null -> Details(model, session)
            model.hasFailed -> RetryMessage(PlayingText.FAILED, model.onRetry, isFirst = true)
            else -> SettingsGroup(title = null) { LoadingRows(count = 4) }
        }
    }
}

@Composable
private fun Details(
    model: PlayingDetailsModel,
    session: PlayingSession,
) {
    var dialog by remember(session.id) { mutableStateOf<PlayingDialog?>(null) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = Space.m, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Header(session)
        Controls(model, session, onDialog = { dialog = it })
        Reason(model, session)
        Graphs(model)
        if (session.details.isNotEmpty()) Panel(PlayingText.DETAILS, Modifier.readsWithKeys()) { TechnicalDetails(session.details) }
        Panel(PlayingText.CONNECTION, Modifier.readsWithKeys()) { Connection(session) }
    }
    if (model.others.isNotEmpty()) {
        SettingsGroup(PlayingText.TOGETHER) {
            model.others.forEach { other ->
                NavigationRow(
                    label = other.userName,
                    onClick = { model.onPlayingClicked(other.id) },
                    description = other.device,
                )
            }
        }
    }
    when (dialog) {
        PlayingDialog.MESSAGE -> MessageDialog(session, model.onSendMessage, onDismiss = { dialog = null })
        PlayingDialog.STOP -> StopDialog(session, model.onStop, onDismiss = { dialog = null })
        null -> Unit
    }
}

private enum class PlayingDialog { MESSAGE, STOP }

@Composable
private fun Header(session: PlayingSession) {
    val position = rememberPosition(session)
    val width = if (windowSize == WindowSize.COMPACT) SMALL_POSTER_WIDTH else POSTER_WIDTH
    Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
        PlayingArtwork(session, Modifier.size(width, if (session.isCover) width else width * POSTER_RATIO))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(session.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                session.subtitle?.let { QuietText(it) }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs), verticalAlignment = Alignment.CenterVertically) {
                PlayingAvatars(session)
                Text(session.peopleTogether, style = MaterialTheme.typography.bodyMedium)
            }
            PlayingBar(session, position)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                QuietText(session.positionLabel(position), Modifier.padding(end = Space.s))
                if (!session.isPaused) session.timeLeft(position)?.let { QuietText(endTimeLabel(it)) }
            }
        }
    }
}

@Composable
private fun Controls(
    model: PlayingDetailsModel,
    session: PlayingSession,
    onDialog: (PlayingDialog) -> Unit,
) {
    FlowRow(
        modifier = Modifier.padding(vertical = Space.xxs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        // Three with icons don't fit next to each other on phones.
        val hasIcons = windowSize != WindowSize.COMPACT
        if (session.canControl) {
            FormButton(
                text = if (session.isPaused) PlayingText.RESUME else PlayingText.PAUSE,
                onClick = if (session.isPaused) model.onResume else model.onPause,
                modifier = Modifier.keepsFocus(isFirst = true),
                icon = if (session.isPaused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
            )
            FormButton(
                text = PlayingText.MESSAGE,
                onClick = { onDialog(PlayingDialog.MESSAGE) },
                modifier = Modifier.keepsFocus(),
                icon = Icons.AutoMirrored.Rounded.Message
                    .takeIf { hasIcons },
            )
        }
        FormButton(
            text = PlayingText.STOP,
            onClick = { onDialog(PlayingDialog.STOP) },
            modifier = Modifier.keepsFocus(isFirst = !session.canControl),
            kind = ButtonKind.DANGEROUS,
            icon = Icons.Rounded.Stop.takeIf { hasIcons },
        )
    }
    if (!session.canControl) QuietText(PlayingText.NOT_CONTROLLED)
}

@Composable
private fun Reason(
    model: PlayingDetailsModel,
    session: PlayingSession,
) {
    val heading = session.reasonHeading ?: return
    CardBox {
        Row(Modifier.padding(Space.m), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
            Icon(session.methodIcon, contentDescription = null, modifier = Modifier.size(20.dp), tint = TranscodingColor)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(heading, style = MaterialTheme.typography.titleMedium)
                session.reason?.let { QuietText(it) }
                model.onChangeLimit?.let { TextButton(onClick = it, modifier = Modifier.keepsFocus()) { Text(PlayingText.CHANGE_LIMIT) } }
            }
        }
    }
}

@Composable
private fun Graphs(model: PlayingDetailsModel) {
    val bandwidth = model.bandwidth
    val speed = model.speed
    if (bandwidth == null && speed == null) return
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        if (bandwidth != null && speed != null && maxWidth >= TWO_COLUMNS_WIDTH) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                GraphPanel(PlayingText.BANDWIDTH, bandwidth, BandwidthColor, Modifier.weight(1f))
                GraphPanel(PlayingText.SPEED, speed, TranscodingColor, Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(Space.s)) {
                if (bandwidth != null) GraphPanel(PlayingText.BANDWIDTH, bandwidth, BandwidthColor)
                if (speed != null) GraphPanel(PlayingText.SPEED, speed, TranscodingColor)
            }
        }
    }
}

@Composable
private fun Panel(
    title: String,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    CardBox(modifier) {
        Column(Modifier.padding(Space.m), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
            content()
        }
    }
}

/** The focus reads all of it at once. */
@Composable
private fun Modifier.readsWithKeys(): Modifier =
    if (LocalKeyFocus.current.isShown) scrollsWithKeys().semantics(mergeDescendants = true) {} else this

@Composable
private fun TechnicalDetails(details: List<PlayingDetail>) {
    Column {
        TableRow {
            QuietText("", Modifier.weight(LABEL_WEIGHT))
            QuietText("Original", Modifier.weight(1f))
            QuietText("Sent", Modifier.weight(1f))
        }
        details.forEach { detail ->
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TableRow {
                QuietText(detail.label, Modifier.weight(LABEL_WEIGHT))
                Text(detail.original ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                if (detail.sent != null && detail.sent == detail.original) {
                    QuietText(PlayingText.UNCHANGED, Modifier.weight(1f))
                } else {
                    Text(detail.sent ?: "–", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

private const val LABEL_WEIGHT = 0.6f

/** Screen readers read it at once. */
@Composable
private fun TableRow(content: @Composable RowScope.() -> Unit) =
    Row(
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}.padding(vertical = Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
        content = content,
    )

@Composable
private fun Connection(session: PlayingSession) {
    val clockTime = rememberClockTime()
    val now = rememberNow()
    val rows = listOfNotNull(
        session.device?.let { "Device" to it },
        session.app?.takeIf { it != session.device }?.let { "App" to it },
        session.networkName?.let { "Network" to it },
        session.startedAt?.let { "Started" to "${clockTime(it)}, ${startedAgo(it, now)}" },
        session.transcoder?.let { "Transcoder" to listOfNotNull(it, session.transcoderSteps).joinToString("\n") },
    )
    Column {
        rows.forEachIndexed { index, (label, value) ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TableRow {
                QuietText(label)
                Text(value, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, textAlign = TextAlign.End)
            }
        }
    }
}

@Composable
private fun GraphPanel(
    title: String,
    graph: PlayingGraph,
    color: Color,
    modifier: Modifier = Modifier,
) {
    var isTable by rememberSaveable { mutableStateOf(false) }
    var chosen by remember { mutableStateOf<Int?>(null) }
    val index = chosen?.takeIf { it < graph.size && !isTable }
    Panel(title, modifier) {
        Text(
            text = index?.let { "${graph.valueLabel(it)} · ${graph.timeLabel(it)}" } ?: graph.latest.orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (graph.isTooSlow) Text(PlayingText.TOO_SLOW, style = MaterialTheme.typography.bodySmall, color = WarningColor)
        if (isTable) {
            graph.rows.forEach { (time, value) ->
                TableRow {
                    QuietText(time, Modifier.weight(1f))
                    Text(value, style = MaterialTheme.typography.bodySmall)
                }
            }
        } else {
            GraphPlot(title, graph, color, index, onChoose = { chosen = it })
        }
        val other = if (isTable) "chart" else "table"
        TextButton(
            onClick = { isTable = !isTable },
            modifier = Modifier.offset(x = -Space.s).keepsFocus().semantics { contentDescription = "Show $title as $other" },
        ) { Text("Show as $other") }
    }
}

@Composable
private fun GraphPlot(
    title: String,
    graph: PlayingGraph,
    color: Color,
    index: Int?,
    onChoose: (Int?) -> Unit,
) {
    val lineColor = MaterialTheme.colorScheme.outlineVariant
    val crosshairColor = MaterialTheme.colorScheme.onSurface
    val value = index?.let { "${graph.valueLabel(it)}, ${graph.timeLabel(it)}" } ?: graph.summary
    Column(verticalArrangement = Arrangement.spacedBy(Space.xxs)) {
        Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
            Column(Modifier.fillMaxHeight(), verticalArrangement = Arrangement.SpaceBetween, horizontalAlignment = Alignment.End) {
                listOf(graph.topLabel, graph.middleLabel, "0").forEach { AxisText(it) }
            }
            Canvas(
                Modifier
                    .weight(1f)
                    .height(GRAPH_HEIGHT)
                    .semantics {
                        contentDescription = title
                        stateDescription = value
                    }.onFocusChanged { if (!it.isFocused) onChoose(null) }
                    .keepsFocus()
                    .focusRing(Corners.small)
                    .choosesWithKeys(graph, index, onChoose)
                    .focusable()
                    .choosesWithPointer(graph, onChoose),
            ) { drawGraph(graph, color, lineColor, crosshairColor, index) }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            AxisText("10 min ago")
            if (graph.realTime != null) AxisText("- - ${PlayingText.REAL_TIME}", ReferenceColor)
            AxisText("Now")
        }
    }
}

@Composable
private fun AxisText(
    text: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
) = Text(text, style = MaterialTheme.typography.labelSmall, color = color)

/** Left and Right stay inside, Up and Down leave it. */
private fun Modifier.choosesWithKeys(
    graph: PlayingGraph,
    index: Int?,
    onChoose: (Int?) -> Unit,
): Modifier =
    onKeyEvent { event ->
        val direction = when (event.key) {
            Key.DirectionLeft -> -1
            Key.DirectionRight -> 1
            else -> return@onKeyEvent false
        }
        if (event.type == KeyEventType.KeyDown) {
            val step = if (event.isShiftPressed) LARGE_STEP else 1
            onChoose(((index ?: graph.size) + direction * step).coerceIn(0, graph.size - 1))
        }
        true
    }

/** A finger can still scroll the page up and down. */
@Composable
private fun Modifier.choosesWithPointer(
    graph: PlayingGraph,
    onChoose: (Int?) -> Unit,
): Modifier {
    val present by rememberUpdatedState(graph)
    val choose by rememberUpdatedState(onChoose)
    return pointerInput(Unit) { detectTapGestures { choose(present.indexAt(it.x / size.width)) } }
        .pointerInput(Unit) { detectHorizontalDragGestures { change, _ -> choose(present.indexAt(change.position.x / size.width)) } }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    val change = event.changes.first()
                    if (change.type != PointerType.Mouse) continue
                    when (event.type) {
                        PointerEventType.Move -> choose(present.indexAt(change.position.x / size.width))
                        PointerEventType.Exit -> choose(null)
                    }
                }
            }
        }
}

private fun DrawScope.drawGraph(
    graph: PlayingGraph,
    color: Color,
    lineColor: Color,
    crosshairColor: Color,
    index: Int?,
) {
    val thin = 1.dp.toPx()
    listOf(0f, .5f, 1f).forEach { y -> drawLine(lineColor, Offset(0f, y * size.height), Offset(size.width, y * size.height), thin) }
    graph.lines.forEach { points ->
        val places = points.map { Offset(it.x * size.width, (1 - it.y) * size.height) }
        // One value alone would be invisible.
        val start = if (places.size == 1) places.first() - Offset(2 * thin, 0f) else places.first()
        val line = Path().apply {
            moveTo(start.x, start.y)
            places.forEach { lineTo(it.x, it.y) }
        }
        val area = Path().apply {
            addPath(line)
            lineTo(places.last().x, size.height)
            lineTo(start.x, size.height)
            close()
        }
        drawPath(area, color.copy(alpha = .12f))
        drawPath(line, color, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
    graph.realTime?.let { height ->
        val y = (1 - height) * size.height
        val dashes = PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 4.dp.toPx()))
        drawLine(ReferenceColor, Offset(0f, y), Offset(size.width, y), thin, pathEffect = dashes)
    }
    if (index == null) return
    val x = graph.x(index) * size.width
    drawLine(crosshairColor.copy(alpha = .6f), Offset(x, 0f), Offset(x, size.height), thin)
    graph.point(index)?.let { point ->
        val center = Offset(x, (1 - point.y) * size.height)
        drawCircle(crosshairColor, radius = 5.dp.toPx(), center = center)
        drawCircle(color, radius = 4.dp.toPx(), center = center)
    }
}

@Composable
private fun MessageDialog(
    session: PlayingSession,
    onSend: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    var isMissing by remember { mutableStateOf(false) }
    val send = {
        isMissing = text.isBlank()
        if (!isMissing) {
            onDismiss()
            onSend(text)
        }
    }
    FormFrame(
        title = "Message to ${session.userName}",
        mainText = "Send",
        onMain = send,
        onClose = onDismiss,
        hasChanges = text.isNotBlank() && text !in PlayingText.SUGGESTIONS,
        isBusy = false,
        isLow = true,
    ) {
        val error = "Enter a message.".takeIf { isMissing && text.isBlank() }
        // Typing takes long with a remote control.
        val isTelevision = LocalKeyFocus.current.isTelevision
        if (isTelevision) SuggestionList(text, onChoose = { text = it })
        MessageField("Message", text, onChange = { text = it }, onDone = send, error = error)
        if (error != null) FieldError(error) else FieldHelp(PlayingText.MESSAGE_HINT)
        if (!isTelevision) {
            FlowRow(Modifier.padding(top = Space.s), horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                PlayingText.SUGGESTIONS.forEach { suggestion ->
                    ChoiceChip(label = suggestion, isSelected = text == suggestion, onClick = { text = suggestion })
                }
            }
        }
    }
}

/** On TVs, where pressing one leads on to the button that sends it. */
@Composable
private fun SuggestionList(
    text: String,
    onChoose: (String) -> Unit,
) {
    val focus = LocalFormFrame.current?.focus
    OptionList(
        options = PlayingText.SUGGESTIONS.map { SettingOption(it, it) },
        selected = text,
        onChoose = {
            onChoose(it)
            focus?.moveToButtons()
        },
        modifier = Modifier.padding(bottom = Space.m),
    )
}

@Composable
private fun StopDialog(
    session: PlayingSession,
    onStop: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    var text by rememberSaveable { mutableStateOf("") }
    val stop = {
        onDismiss()
        onStop(text.ifBlank { null })
    }
    val question = "Playback stops for ${session.userName}. They can start it again."
    if (!session.canControl) {
        // Other players couldn't show a message.
        QuestionDialog("Stop ${session.title}?", question, PlayingText.STOP, onDismiss, onConfirm = stop)
        return
    }
    FormFrame(
        title = "Stop ${session.title}?",
        mainText = PlayingText.STOP,
        onMain = stop,
        onClose = onDismiss,
        hasChanges = false,
        isBusy = false,
        isLow = true,
    ) {
        Text(question, Modifier.padding(bottom = Space.m), style = MaterialTheme.typography.bodyLarge)
        FieldLabel(PlayingText.STOP_MESSAGE, Modifier.clearAndSetSemantics {})
        MessageField(PlayingText.STOP_MESSAGE, text, onChange = { text = it }, onDone = stop)
    }
}

@Composable
private fun MessageField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    onDone: () -> Unit,
    error: String? = null,
) = TextInput(
    value = value,
    onValueChange = onChange,
    name = label,
    end = FieldEnd(hasNext = false, onDone = onDone),
    keyboard = FieldKind.TEXT.keyboard(ImeAction.Done),
    error = error,
    maxLength = MAX_SESSION_MESSAGE,
)
