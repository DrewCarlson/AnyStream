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
package anystream.ui.calendar

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.presentation.calendar.CalendarItem
import anystream.presentation.calendar.CalendarScreenModel
import anystream.presentation.calendar.shortLabel
import anystream.presentation.calendar.toSpokenDay
import anystream.presentation.calendar.weekdaysFrom
import anystream.ui.theme.Corners
import anystream.ui.theme.Motion
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.prefersReducedMotion
import kotlinx.coroutines.launch
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.plus
import kotlinx.datetime.yearMonth
import kotlin.math.abs

private const val COLUMNS = 7
private const val SHOWN_DOTS = 3

/** Of days in the months beside the one that is shown. */
private const val OTHER_MONTH_ALPHA = 0.4f

/** Moves the focus to the selected day of a [DayGrid]. */
@Stable
internal class DayFocus {
    private val days = mutableMapOf<LocalDate, FocusRequester>()

    fun of(day: LocalDate): FocusRequester = days.getOrPut(day) { FocusRequester() }

    fun request(day: LocalDate) {
        of(day).requestFocus()
    }
}

/**
 * Weeks below each other. The arrow keys select a day, also one of another month.
 *
 * @param leadsOn whether Down in the last week selects a day of the next one, otherwise it leaves the grid.
 * @param onOpen when a day is pressed, which also selects it.
 */
@Composable
internal fun DayGrid(
    model: CalendarScreenModel,
    weeks: List<List<LocalDate>>,
    cellHeight: Dp,
    leadsOn: Boolean,
    modifier: Modifier = Modifier,
    focus: DayFocus = remember { DayFocus() },
    gap: Dp = 0.dp,
    onOpen: (LocalDate) -> Unit = {},
    cell: @Composable (day: LocalDate) -> Unit,
) {
    val days = weeks.flatten()
    val selected = model.selected

    /** Selected with a key, the focus follows once the day is on the screen. */
    var moved by remember { mutableStateOf<LocalDate?>(null) }
    LaunchedEffect(selected) {
        if (moved == selected) focus.request(selected)
        moved = null
    }

    fun move(count: Int): Boolean {
        val day = (moved ?: selected).plus(count, DateTimeUnit.DAY)
        moved = day
        model.onSelect(day)
        return true
    }
    Layout(
        modifier = modifier
            .fillMaxWidth()
            .onKeyEvent { event ->
                if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
                val index = days.indexOf(moved ?: selected)
                when (event.key) {
                    Key.DirectionLeft -> index % COLUMNS != 0 && move(-1)
                    Key.DirectionRight -> index % COLUMNS != COLUMNS - 1 && move(1)
                    Key.DirectionUp -> index >= COLUMNS && move(-COLUMNS)
                    Key.DirectionDown -> (leadsOn || index < days.size - COLUMNS) && move(COLUMNS)
                    else -> false
                }
            }.focusProperties { onEnter = { focus.request(selected) } }
            .focusGroup(),
        content = {
            days.forEach { day ->
                key(day) {
                    DayCell(
                        model = model,
                        day = day,
                        onClick = {
                            model.onSelect(day)
                            onOpen(day)
                        },
                        modifier = Modifier.focusRequester(focus.of(day)),
                    ) { cell(day) }
                }
            }
        },
    ) { measurables, constraints ->
        val space = gap.roundToPx()
        val width = constraints.maxWidth
        val height = cellHeight.roundToPx()

        fun start(column: Int) = (width + space) * column / COLUMNS
        val cells = measurables.mapIndexed { index, measurable ->
            val column = index % COLUMNS
            measurable.measure(Constraints.fixed(start(column + 1) - space - start(column), height))
        }
        layout(width, (height + space) * weeks.size - space) {
            cells.forEachIndexed { index, cell -> cell.placeRelative(start(index % COLUMNS), index / COLUMNS * (height + space)) }
        }
    }
}

@Composable
private fun DayCell(
    model: CalendarScreenModel,
    day: LocalDate,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val isSelected = day == model.selected
    val spoken = day.toSpokenDay(model.days[day].orEmpty().size)
    Box(
        modifier = modifier
            .keepsFocus(isFirst = isSelected)
            .focusShape(Corners.small)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics {
                contentDescription = spoken
                selected = isSelected
                if (day == model.today) stateDescription = "Today"
            },
    ) {
        Box(Modifier.fillMaxSize().clearAndSetSemantics {}, propagateMinConstraints = true) { content() }
    }
}

/** Above the columns of a [DayGrid]. The days tell it to screen readers. */
@Composable
internal fun WeekdayNames(
    model: CalendarScreenModel,
    modifier: Modifier = Modifier,
    gap: Dp = 0.dp,
    textAlign: TextAlign = TextAlign.Center,
) {
    Row(modifier.fillMaxWidth().clearAndSetSemantics {}, horizontalArrangement = Arrangement.spacedBy(gap)) {
        weekdaysFrom(model.firstDayOfWeek).forEach { day ->
            Text(
                text = day.shortLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = textAlign,
                maxLines = 1,
                overflow = TextOverflow.Clip,
                modifier = Modifier.weight(1f).padding(
                    vertical = Space.xxs,
                    horizontal = if (textAlign ==
                        TextAlign.Start
                    ) {
                        Space.xs
                    } else {
                        0.dp
                    },
                ),
            )
        }
    }
}

/** The number of a day. It is filled when the day is selected, and has a ring today. */
@Composable
internal fun DayNumber(
    day: LocalDate,
    isToday: Boolean,
    isSelected: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 32.dp,
) {
    val scheme = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .sizeIn(minWidth = size, minHeight = size)
            .background(
                color = when {
                    isSelected && isToday -> scheme.primary
                    isSelected -> scheme.onSurface
                    else -> Color.Transparent
                },
                shape = Corners.full,
            ).then(if (isToday && !isSelected) Modifier.border(1.5.dp, scheme.primary, Corners.full) else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = "${day.day}",
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (isToday || isSelected) FontWeight.Bold else FontWeight.Medium,
            color = if (isSelected && !isToday) scheme.surface else scheme.onSurface,
            maxLines = 1,
        )
    }
}

/** A day whose releases are listed elsewhere, so it only has marks for them. */
@Composable
internal fun DotsCell(
    model: CalendarScreenModel,
    day: LocalDate,
    isInPeriod: Boolean = true,
) {
    Column(
        modifier = Modifier.alpha(if (isInPeriod || day == model.selected) 1f else OTHER_MONTH_ALPHA),
        verticalArrangement = Arrangement.spacedBy(Space.xxs, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        DayNumber(day, isToday = day == model.today, isSelected = day == model.selected)
        Row(Modifier.height(6.dp), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
            model.days[day]
                .orEmpty()
                .take(SHOWN_DOTS)
                .forEach { KindDot(it.kind) }
        }
    }
}

/** A day with as many of its releases as fit into its [height]. */
@Composable
internal fun ReleasesCell(
    model: CalendarScreenModel,
    day: LocalDate,
    height: Dp,
) {
    val isInMonth = day.yearMonth == model.month
    val items = model.days[day].orEmpty()
    val lineHeight = with(LocalDensity.current) {
        MaterialTheme.typography.labelMedium.lineHeight
            .toDp()
    } + Space.xxs
    val room = ((height - CELL_NUMBER - CELL_PADDING * 2 - Space.xxs) / lineHeight).toInt().coerceAtLeast(1)
    val shown = if (items.size <= room) items else items.take(room - 1)
    Column(
        modifier = Modifier
            .background(if (isInMonth) MaterialTheme.colorScheme.surfaceContainerLow else Color.Transparent)
            .padding(CELL_PADDING)
            .alpha(if (isInMonth) 1f else OTHER_MONTH_ALPHA),
    ) {
        DayNumber(
            day = day,
            isToday = day == model.today,
            isSelected = day == model.selected,
            modifier = Modifier.padding(bottom = Space.xxs),
            size = CELL_NUMBER,
        )
        shown.forEach { ReleaseLine(it, Modifier.height(lineHeight)) }
        if (shown.size < items.size) {
            Text(
                text = "+${items.size - shown.size} more",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.padding(start = Space.xs),
            )
        }
    }
}

private val CELL_NUMBER = 26.dp
private val CELL_PADDING = 6.dp

@Composable
private fun ReleaseLine(
    item: CalendarItem,
    modifier: Modifier = Modifier,
) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.sizeIn(minWidth = 3.dp, minHeight = 12.dp).background(item.kind.color, Corners.full))
        Text(item.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** How much of the way of a finger the page moves. */
private const val DRAG_SPEED = 0.6f
private val DRAG_THRESHOLD = 40.dp
private val FLING_SPEED = 600.dp
private val ENTER_DISTANCE = 64.dp

/** A finger moves to the [page] before or after, and it comes in from its side. The content stays the same one, with its focus. */
@Composable
internal fun <T : Comparable<T>> Modifier.pages(
    page: T,
    onMove: (Int) -> Unit,
): Modifier {
    if (LocalKeyFocus.current.isTelevision) return this
    val scope = rememberCoroutineScope()
    val isStill = prefersReducedMotion()
    val offset = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(page) }
    val density = LocalDensity.current
    val enter = with(density) { ENTER_DISTANCE.toPx() }
    LaunchedEffect(page) {
        if (page == shown) return@LaunchedEffect
        val side = if (page > shown) 1 else -1
        shown = page
        offset.snapTo(if (isStill) 0f else side * enter)
        offset.animateTo(0f, Motion.enter())
    }
    val state = rememberDraggableState { delta -> scope.launch { offset.snapTo(offset.value + delta * DRAG_SPEED) } }
    return draggable(
        state = state,
        orientation = Orientation.Horizontal,
        onDragStopped = { velocity ->
            val isFar = with(density) { abs(offset.value) > DRAG_THRESHOLD.toPx() || abs(velocity) > FLING_SPEED.toPx() }
            val direction = if (abs(offset.value) > with(density) { DRAG_THRESHOLD.toPx() }) offset.value else velocity
            if (isFar) onMove(if (direction < 0) 1 else -1) else offset.animateTo(0f, Motion.enter())
        },
    ).graphicsLayer {
        translationX = offset.value
        alpha = (1f - abs(offset.value) / (enter * 2)).coerceIn(0.3f, 1f)
    }
}
