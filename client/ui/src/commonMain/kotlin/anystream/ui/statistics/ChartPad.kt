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
package anystream.ui.statistics

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsKind
import anystream.models.api.StatsMethod
import anystream.presentation.statistics.ChartTip
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.isCanceled
import anystream.ui.util.isScreenReaderOn
import anystream.ui.util.keepsFocus
import kotlin.math.roundToInt

/** Checked against [MaterialTheme]'s containers for contrast, and for color blindness next to each other. */
internal object StatsColors {
    val shows = Color(0xFF338CED)
    val method = Color(0xFF8B78EA)
    val nothing = Color.White.copy(alpha = 0.08f)
    val line = Color.White.copy(alpha = 0.1f)
    val baseline = Color.White.copy(alpha = 0.25f)
    val marked = Color.White.copy(alpha = 0.1f)
    val muted = Color(0xFF4A5160)

    /** From little to much, for the levels from 1 on. */
    private val amounts = listOf(0xFF1A4A84, 0xFF1F5CB0, 0xFF2473CF, 0xFF4A9BEF, 0xFF8ABDF6, 0xFFC8DFFC).map(::Color)

    /** Not watched, once, twice and more often. */
    private val watched = listOf(nothing, shows, Color(0xFF7DB7F5), Color(0xFFC3DEFB))

    fun ofLevel(level: Int): Color = if (level <= 0) nothing else amounts[(level - 1).coerceAtMost(amounts.lastIndex)]

    fun ofTimes(times: Int): Color = watched[times.coerceIn(0, watched.lastIndex)]
}

internal val StatsKind?.color: Color
    get() = when (this) {
        StatsKind.SHOWS, null -> StatsColors.shows
        StatsKind.MOVIES -> Color(0xFFE76624)
        StatsKind.MUSIC -> Color(0xFF00A888)
        StatsKind.AUDIOBOOKS -> Color(0xFFD28E05)
    }

internal val StatsMethod.color: Color
    get() = when (this) {
        StatsMethod.DIRECT -> Color(0xFF69707E)
        StatsMethod.STREAM -> Color(0xFFB4B9C4)
        StatsMethod.TRANSCODE -> StatsColors.method
    }

/** The columns or cells of a chart. */
internal class ChartParts(
    val count: Int,
    /** Where the focus starts. */
    val initial: Int,
    val tipOf: (Int) -> ChartTip,
    /** What can be pressed, which can be larger than what is drawn. */
    val boundsOf: Density.(index: Int, size: Size) -> Rect,
    /** The part that is next to another one, null at the edges. */
    val next: (index: Int, direction: FocusDirection) -> Int?,
    /** Null when a part only has a value. */
    val onOpen: ((Int) -> Unit)?,
    /** False for what hasn't come yet. */
    val isUsed: (Int) -> Boolean = { true },
    /** False for what has nothing behind it, only its value can be read. */
    val canOpen: (Int) -> Boolean = { true },
    /** Above it is the box with the value. */
    val tipTopOf: Density.(index: Int, size: Size) -> Float = { index, size -> boundsOf(index, size).top },
    /** With a mouse or pencil, a finger scrolls the page. Null when only single parts can be opened. */
    val onOpenAll: ((first: Int, last: Int) -> Unit)? = null,
) {
    val used: List<Int> get() = (0 until count).filter(isUsed)

    /** What opens a part, null when there is nothing behind it. */
    fun openerOf(index: Int): (() -> Unit)? = onOpen?.takeIf { canOpen(index) }?.let { open -> { open(index) } }

    /** Passes over what hasn't come yet. */
    fun nextUsed(
        index: Int,
        direction: FocusDirection,
    ): Int? = generateSequence(next(index, direction)) { next(it, direction) }.firstOrNull(isUsed)

    /** The closest one, so that narrow columns can be touched. */
    fun Density.find(
        place: Offset,
        size: Size,
    ): Int? {
        fun distance(index: Int): Float =
            boundsOf(index, size).run {
                val x = (left - place.x).coerceAtLeast(place.x - right).coerceAtLeast(0f)
                val y = (top - place.y).coerceAtLeast(place.y - bottom).coerceAtLeast(0f)
                x * x + y * y
            }
        // The later ones are drawn above the others.
        val closest = used.asReversed().minByOrNull(::distance) ?: return null
        val reach = 24.dp.toPx()
        return closest.takeIf { distance(it) <= reach * reach }
    }
}

/** To the next one of a row that goes from left to right. */
internal fun nextInRow(
    index: Int,
    count: Int,
    direction: FocusDirection,
): Int? =
    when (direction) {
        FocusDirection.Left -> index - 1
        FocusDirection.Right -> index + 1
        else -> null
    }?.takeIf { it in 0 until count }

/** To the next one of a grid that is filled row by row. */
internal fun nextInGrid(
    index: Int,
    count: Int,
    columns: Int,
    direction: FocusDirection,
): Int? =
    when (direction) {
        FocusDirection.Left -> (index - 1).takeIf { index % columns > 0 }
        FocusDirection.Right -> (index + 1).takeIf { it % columns > 0 }
        FocusDirection.Up -> index - columns
        FocusDirection.Down -> index + columns
        else -> null
    }?.takeIf { it in 0 until count }

/**
 * A chart is one stop for the focus, the arrow keys move inside of it until they reach its edge. A mouse shows the values below it. The
 * first touch does that too and the second one opens the part, because most of them are too small to be sure what was touched.
 *
 * @param drawParts draws everything, with the part that is marked or null, and the ones that are being selected.
 */
@Composable
internal fun ChartPad(
    name: String,
    parts: ChartParts,
    height: Dp,
    modifier: Modifier = Modifier,
    drawParts: DrawScope.(marked: Int?, brushed: IntRange?) -> Unit,
) {
    if (parts.count == 0) return
    val currentParts by rememberUpdatedState(parts)
    val initial = parts.initial.coerceIn(0, parts.count - 1)
    var lastSelected by rememberSaveable(parts.count) { mutableIntStateOf(initial) }
    // Another time can have as many parts, of which less have come yet.
    val selected = lastSelected.takeIf(parts.isUsed) ?: initial
    var isFocused by remember { mutableStateOf(false) }
    var hovered by remember(parts.count) { mutableStateOf<Int?>(null) }
    var touched by remember(parts.count) { mutableStateOf<Int?>(null) }
    var brushed by remember(parts.count) { mutableStateOf<IntRange?>(null) }
    var isPressed by remember { mutableStateOf(false) }
    val marked = hovered ?: touched ?: selected.takeIf { isFocused && LocalKeyFocus.current.isShown }
    val description = "$name. ${parts.tipOf(selected).spoken}"

    fun onKey(
        key: Key,
        type: KeyEventType,
        isCanceled: Boolean,
    ): Boolean {
        val direction = when (key) {
            Key.DirectionLeft -> FocusDirection.Left
            Key.DirectionRight -> FocusDirection.Right
            Key.DirectionUp -> FocusDirection.Up
            Key.DirectionDown -> FocusDirection.Down
            else -> null
        }
        if (key == Key.DirectionCenter || key == Key.Enter || key == Key.NumPadEnter) {
            // The release of a key that opened this page doesn't belong to it.
            if (type == KeyEventType.KeyUp && isPressed && !isCanceled) parts.openerOf(selected)?.invoke()
            isPressed = type == KeyEventType.KeyDown
            return true
        }
        if (type != KeyEventType.KeyDown) return false
        val next = when {
            direction != null -> parts.nextUsed(selected, direction)
            key == Key.MoveHome -> parts.used.firstOrNull()
            key == Key.MoveEnd -> parts.used.lastOrNull()
            else -> null
        } ?: return false
        touched = null
        hovered = null
        lastSelected = next
        return true
    }
    Box(
        modifier
            .fillMaxWidth()
            .height(height)
            .pointerInput(parts.count) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.first()
                        hovered = if (change.type == PointerType.Touch || event.type == PointerEventType.Exit) {
                            null
                        } else {
                            with(currentParts) { find(change.position, Size(size.width.toFloat(), size.height.toFloat())) }
                        }
                    }
                }
            }.pointerInput(parts.count) {
                fun partAt(place: Offset) = with(currentParts) { find(place, Size(size.width.toFloat(), size.height.toFloat())) }
                awaitEachGesture {
                    val down = awaitFirstDown()
                    val first = partAt(down.position)
                    val onOpenAll = currentParts.onOpenAll
                    if (down.type == PointerType.Touch || onOpenAll == null || first == null) {
                        val up = waitForUpOrCancellation() ?: return@awaitEachGesture
                        val part = partAt(up.position) ?: return@awaitEachGesture
                        up.consume()
                        lastSelected = part
                        if (down.type != PointerType.Touch || touched == part) {
                            touched = null
                            currentParts.openerOf(part)?.invoke()
                        } else {
                            touched = part
                        }
                    } else {
                        down.consume()
                        val isReleased = drag(down.id) { change ->
                            change.consume()
                            val last = partAt(change.position.copy(y = down.position.y))
                            brushed = if (last == null || last == first) null else minOf(first, last)..maxOf(first, last)
                        }
                        val all = brushed
                        brushed = null
                        when {
                            !isReleased -> Unit
                            all != null -> onOpenAll(all.first, all.last)
                            else -> currentParts.openerOf(first)?.invoke()
                        }
                    }
                }
            }.keepsFocus()
            .onFocusChanged {
                isFocused = it.isFocused
                if (!it.isFocused) isPressed = false
            }.onKeyEvent { onKey(it.key, it.type, it.isCanceled) }
            .focusable()
            .semantics {
                contentDescription = description
                val onOpen = parts.openerOf(selected) ?: return@semantics
                role = Role.Button
                onClick(label = "Open") {
                    onOpen()
                    true
                }
            }.drawBehind { drawParts(marked, brushed) },
    ) {
        if (isScreenReaderOn()) PartNodes(parts, Modifier.matchParentSize())
        if (marked != null) {
            PlacedTip(
                parts = parts,
                index = marked,
                // Touching the box is easier than the same column again.
                onOpen = parts.openerOf(marked)?.takeIf { touched == marked && hovered == null }?.let { open ->
                    {
                        touched = null
                        open()
                    }
                },
                modifier = Modifier.matchParentSize(),
            )
        }
    }
}

/** What is drawn doesn't exist for screen readers. */
@Composable
private fun PartNodes(
    parts: ChartParts,
    modifier: Modifier = Modifier,
) {
    val used = parts.used
    Layout(
        content = {
            used.forEach { index ->
                Box(
                    Modifier.semantics {
                        contentDescription = parts.tipOf(index).spoken
                        val onOpen = parts.openerOf(index) ?: return@semantics
                        role = Role.Button
                        onClick(label = "Open") {
                            onOpen()
                            true
                        }
                    },
                )
            }
        },
        modifier = modifier,
    ) { measurables, constraints ->
        val size = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val places = used.map { with(parts) { boundsOf(it, size) } }
        val boxes = measurables.mapIndexed { index, box ->
            box.measure(
                Constraints.fixed(
                    places[index].width.roundToInt().coerceAtLeast(1),
                    places[index].height.roundToInt().coerceAtLeast(1),
                ),
            )
        }
        layout(constraints.maxWidth, constraints.maxHeight) {
            boxes.forEachIndexed { index, box -> box.place(places[index].left.roundToInt(), places[index].top.roundToInt()) }
        }
    }
}

@Composable
private fun PlacedTip(
    parts: ChartParts,
    index: Int,
    onOpen: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Layout(content = { TipBox(parts.tipOf(index), onOpen) }, modifier = modifier) { measurables, constraints ->
        val box = measurables.first().measure(Constraints(maxWidth = minOf(260.dp.roundToPx(), constraints.maxWidth)))
        val size = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
        val center = with(parts) { boundsOf(index, size) }.center.x
        val top = with(parts) { tipTopOf(index, size) }
        layout(constraints.maxWidth, constraints.maxHeight) {
            box.place(
                x = (center - box.width / 2f).roundToInt().coerceIn(0, constraints.maxWidth - box.width),
                y = (top - box.height - 8.dp.toPx()).roundToInt(),
                zIndex = 1f,
            )
        }
    }
}

@Composable
private fun TipBox(
    tip: ChartTip,
    onOpen: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .background(scheme.surfaceContainerHighest, Corners.small)
            .border(1.dp, StatsColors.baseline, Corners.small)
            .then(if (onOpen == null) Modifier.clearAndSetSemantics {} else Modifier.clickable(role = Role.Button, onClick = onOpen))
            .padding(horizontal = Space.s, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(tip.value, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(tip.label, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
        tip.rows.forEach { row ->
            LegendItem("${row.label} ${row.value}", color = row.kind?.color ?: Color.White, isLine = row.kind == null)
        }
        if (onOpen != null) {
            Text("Open", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = Space.xxs))
        }
    }
}

/** A color with what it stands for. */
@Composable
internal fun LegendItem(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    /** For the time before, which is a line above the columns. */
    isLine: Boolean = false,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(width = 10.dp, height = if (isLine) 2.dp else 10.dp)
                .background(color, RoundedCornerShape(if (isLine) 0.dp else 3.dp)),
        )
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
