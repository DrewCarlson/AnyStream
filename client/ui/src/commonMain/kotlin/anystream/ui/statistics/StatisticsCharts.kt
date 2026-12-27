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
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsPlay
import anystream.models.api.StatsSeason
import anystream.presentation.statistics.CalendarCell
import anystream.presentation.statistics.ChartTip
import anystream.presentation.statistics.ColumnChart
import anystream.presentation.statistics.ColumnGroup
import anystream.presentation.statistics.DayTimeline
import anystream.presentation.statistics.HeatCell
import anystream.presentation.statistics.MAX_LEVEL
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.finishedText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.rangeOfColumns
import anystream.ui.components.Avatar
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import kotlinx.datetime.LocalDate
import kotlin.math.abs
import kotlin.time.Duration
import anystream.presentation.statistics.Column as ChartColumn

private val MAX_COLUMN_WIDTH = 24.dp
private val AXIS_HEIGHT = 20.dp

/** Above the plot, half of the uppermost label is there. */
private val AXIS_TOP = 8.dp
private val GAP = 2.dp

/** The labels of an axis, which are part of the drawing. */
private class ChartText(
    private val measurer: TextMeasurer,
    private val style: TextStyle,
) {
    fun widthOf(text: String): Int = measurer.measure(text, style).size.width

    /** @param align 0 to start at [place], 0.5 to have it in the middle and 1 to end there. */
    fun DrawScope.write(
        text: String,
        place: Offset,
        align: Float,
    ) {
        val layout = measurer.measure(text, style)
        val left = (place.x - layout.size.width * align).coerceIn(0f, (size.width - layout.size.width).coerceAtLeast(0f))
        drawText(layout, topLeft = Offset(left, place.y - layout.size.height / 2f))
    }

    fun DrawScope.writeOn(
        square: Rect,
        text: String,
        isDark: Boolean,
    ) {
        val layout = measurer.measure(text, style)
        val topLeft = square.center - Offset(layout.size.width / 2f, layout.size.height / 2f)
        drawText(layout, color = if (isDark) Color.Black else Color.White, topLeft = topLeft)
    }

    /** Leaves out what would be on top of the one before. */
    fun DrawScope.writeRow(
        labels: List<Pair<Float, String>>,
        y: Float,
    ) {
        var end = Float.NEGATIVE_INFINITY
        labels.forEach { (x, text) ->
            val half = widthOf(text) / 2f
            if (x - half < end) return@forEach
            write(text, Offset(x, y), align = 0.5f)
            end = x + half + 4.dp.toPx()
        }
    }
}

@Composable
private fun rememberChartText(): ChartText {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    return remember(measurer, style) { ChartText(measurer, style) }
}

private fun DrawScope.outline(place: Rect) {
    val stroke = 2.dp.toPx()
    drawRoundRect(
        color = Color.White,
        topLeft = place.topLeft - Offset(stroke / 2, stroke / 2),
        size = Size(place.width + stroke, place.height + stroke),
        cornerRadius = CornerRadius(4.dp.toPx()),
        style = Stroke(stroke),
    )
}

/**
 * Columns over time, each leads to its time.
 *
 * @param onSelect for several columns that were dragged over, null when they can't be.
 */
@Composable
internal fun ColumnsView(
    name: String,
    chart: ColumnChart,
    today: LocalDate,
    onOpen: (StatsRange) -> Unit,
    onSelect: ((StatsRange) -> Unit)?,
    modifier: Modifier = Modifier,
    height: Dp = 200.dp,
) {
    val text = rememberChartText()
    val density = LocalDensity.current
    val axisWidth = remember(chart, text, density) {
        with(density) { (chart.scale.ticks.maxOfOrNull { text.widthOf(it.label) } ?: 0) + 8.dp.toPx() }
    }
    val columns = chart.columns
    val hasLabels = chart.years.isEmpty()
    val bottomSpace = if (hasLabels) AXIS_HEIGHT else 0.dp

    fun Density.plotOf(size: Size) = Rect(axisWidth, AXIS_TOP.toPx(), size.width, size.height - bottomSpace.toPx())

    fun Density.slotOf(
        index: Int,
        size: Size,
    ): Rect {
        val plot = plotOf(size)
        val width = plot.width / columns.size
        return Rect(plot.left + width * index, plot.top, plot.left + width * (index + 1), plot.bottom)
    }
    val parts = ChartParts(
        count = columns.size,
        initial = columns.indexOfLast { !it.isFuture },
        tipOf = { columns[it].tip },
        boundsOf = { index, size -> slotOf(index, size) },
        next = { index, direction -> nextInRow(index, columns.size, direction) },
        onOpen = { onOpen(columns[it].range) },
        isUsed = { !columns[it].isFuture },
        canOpen = { columns[it].canOpen },
        tipTopOf = { index, size ->
            val plot = plotOf(size)
            plot.bottom - plot.height * maxOf(columns[index].height, columns[index].before ?: 0f)
        },
        onOpenAll = onSelect?.let { select -> { first: Int, last: Int -> select(rangeOfColumns(columns[first], columns[last], today)) } },
    )
    Column(modifier) {
        ChartPad(name, parts, height = height + AXIS_TOP + bottomSpace) { marked, brushed ->
            val plot = plotOf(size)
            with(text) {
                chart.scale.ticks.forEach { tick ->
                    val y = plot.bottom - plot.height * tick.position
                    drawLine(StatsColors.line, Offset(plot.left, y), Offset(plot.right, y), 1.dp.toPx())
                    write(tick.label, Offset(plot.left - 8.dp.toPx(), y), align = 1f)
                }
                if (hasLabels) {
                    val labels = columns.mapIndexedNotNull { index, column -> column.axisLabel?.let { slotOf(index, size).center.x to it } }
                    writeRow(labels, plot.bottom + AXIS_HEIGHT.toPx() / 2 + 2.dp.toPx())
                }
            }
            chart.years.drop(1).forEach { year ->
                val x = slotOf(year.firstColumn, size).left
                drawLine(StatsColors.line, Offset(x, plot.top), Offset(x, plot.bottom), 1.dp.toPx())
            }
            columns.forEachIndexed { index, column ->
                val slot = slotOf(index, size)
                if (index == marked || brushed?.contains(index) == true) drawRect(StatsColors.marked, slot.topLeft, slot.size)
                drawColumn(column, slot)
            }
            drawLine(StatsColors.baseline, plot.bottomLeft, plot.bottomRight, 1.dp.toPx())
        }
        if (chart.years.isNotEmpty()) {
            YearRow(chart.years, onOpen, Modifier.padding(start = with(density) { axisWidth.toDp() }))
        }
        val hasBefore = columns.any { it.before != null }
        if (chart.kinds.size > 1 || hasBefore) {
            FlowRow(
                modifier = Modifier.padding(top = Space.xs),
                horizontalArrangement = Arrangement.spacedBy(Space.m),
                verticalArrangement = Arrangement.spacedBy(Space.xxs),
            ) {
                if (chart.kinds.size > 1) chart.kinds.forEach { LegendItem(it.label, it.color) }
                if (hasBefore) LegendItem(chart.beforeLabel, Color.White, isLine = true)
            }
        }
    }
}

private val ChartColumn.height: Float get() = parts.fold(0f) { sum, part -> sum + part.size }

private fun DrawScope.drawColumn(
    column: ChartColumn,
    slot: Rect,
) {
    val gap = GAP.toPx()
    val width = minOf(MAX_COLUMN_WIDTH.toPx(), slot.width - gap).coerceAtLeast(1f)
    val left = slot.center.x - width / 2
    var bottom = slot.bottom
    column.parts.forEachIndexed { index, part ->
        val isLast = index == column.parts.lastIndex
        // Whatever was played has to be visible.
        val height = (slot.height * part.size).coerceAtLeast(gap)
        val shown = if (isLast || height <= 2 * gap) height else height - gap
        val place = Rect(left, bottom - shown, left + width, bottom)
        if (isLast) {
            drawPath(topRounded(place, minOf(4.dp.toPx(), width / 2, shown)), part.kind.color)
        } else {
            drawRect(part.kind.color, place.topLeft, place.size)
        }
        bottom -= height
    }
    column.before?.let { before ->
        val y = slot.bottom - slot.height * before
        val inset = minOf(gap / 2, slot.width / 4)
        drawLine(Color.White, Offset(slot.left + inset, y), Offset(slot.right - inset, y), 2.dp.toPx())
    }
}

private fun topRounded(
    place: Rect,
    radius: Float,
): Path =
    Path().apply {
        moveTo(place.left, place.bottom)
        lineTo(place.left, place.top + radius)
        quadraticTo(place.left, place.top, place.left + radius, place.top)
        lineTo(place.right - radius, place.top)
        quadraticTo(place.right, place.top, place.right, place.top + radius)
        lineTo(place.right, place.bottom)
        close()
    }

/** Below the columns of a long history. A year with only few columns has no place for its name. */
@Composable
private fun YearRow(
    years: List<ColumnGroup>,
    onOpen: (StatsRange) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(modifier.fillMaxWidth()) {
        years.forEach { year ->
            BoxWithConstraints(Modifier.weight(year.columnCount.toFloat())) {
                if (maxWidth < 48.dp) return@BoxWithConstraints
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .keepsFocus()
                        .focusShape(Corners.small)
                        .clickable(role = Role.Button) { onOpen(year.range) }
                        .semantics(mergeDescendants = true) {
                            contentDescription = listOfNotNull(year.label, year.value).joinToString()
                        }.heightIn(min = 48.dp)
                        .padding(vertical = Space.xxs),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(year.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
                    val value = year.value
                    if (value != null && this@BoxWithConstraints.maxWidth >= 56.dp) {
                        Text(
                            text = value,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clearAndSetSemantics {},
                        )
                    }
                }
            }
        }
    }
}

private val CELL_HEIGHT = 22.dp
private val WEEKDAYS = listOf("Mon", "Tue", "Wed", "Thu", "Fri", "Sat", "Sun")

/** The hours of a week, brighter where more was played. */
@Composable
internal fun HeatView(
    name: String,
    rows: List<List<HeatCell>>,
    onOpen: (HeatCell) -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = rememberChartText()
    val cells = remember(rows) { rows.flatten() }
    val columns = rows.firstOrNull()?.size ?: return
    val labelWidth = remember(text) { WEEKDAYS.maxOf(text::widthOf) }

    fun Density.cellOf(
        index: Int,
        size: Size,
    ): Rect {
        val left = labelWidth + 8.dp.toPx()
        val width = (size.width - left) / columns
        val height = CELL_HEIGHT.toPx()
        val gap = GAP.toPx()
        val x = left + width * (index % columns)
        val y = height * (index / columns)
        return Rect(x + gap / 2, y + gap / 2, x + width - gap / 2, y + height - gap / 2)
    }
    val parts = ChartParts(
        count = cells.size,
        initial = remember(cells) { cells.indices.maxByOrNull { cells[it].time } ?: 0 },
        tipOf = { cells[it].tip },
        boundsOf = { index, size -> cellOf(index, size) },
        next = { index, direction -> nextInGrid(index, cells.size, columns, direction) },
        onOpen = { onOpen(cells[it]) },
        canOpen = { cells[it].level > 0 },
    )
    ChartPad(name, parts, height = CELL_HEIGHT * WEEKDAYS.size + AXIS_HEIGHT, modifier = modifier) { marked, _ ->
        cells.forEachIndexed { index, cell -> drawCell(cellOf(index, size), StatsColors.ofLevel(cell.level)) }
        with(text) {
            WEEKDAYS.forEachIndexed { row, day -> write(day, Offset(0f, cellOf(row * columns, size).center.y), align = 0f) }
            val hours = cells.take(columns).withIndex().filter { (_, cell) -> cell.hours.hour % 6 == 0 }
            writeRow(
                labels = hours.map { (index, cell) ->
                    cellOf(index, size).center.x to cell.hours.hour
                        .toString()
                        .padStart(2, '0')
                },
                y = size.height - AXIS_HEIGHT.toPx() / 2,
            )
        }
        marked?.let { outline(cellOf(it, size)) }
    }
}

private fun DrawScope.drawCell(
    place: Rect,
    color: Color,
) = drawRoundRect(color, place.topLeft, place.size, CornerRadius(minOf(3.dp.toPx(), place.width / 3)))

private const val DAYS_OF_WEEK = 7
private const val WEEKS_OF_HALF = 27
private val MIN_CALENDAR_WIDTH = 700.dp

/** Every day of a year, in two halves where the whole one would be too small to be touched. */
@Composable
internal fun CalendarView(
    name: String,
    cells: List<CalendarCell?>,
    onOpen: (LocalDate) -> Unit,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val halves = if (maxWidth < MIN_CALENDAR_WIDTH) cells.chunked(WEEKS_OF_HALF * DAYS_OF_WEEK) else listOf(cells)
        val weeks = (halves.first().size + DAYS_OF_WEEK - 1) / DAYS_OF_WEEK
        val cellSize = minOf(maxWidth / weeks, 24.dp)
        Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
            halves.forEach { half -> if (half.any { it != null }) CalendarPart(name, half, cellSize, onOpen) }
        }
    }
}

@Composable
private fun CalendarPart(
    name: String,
    cells: List<CalendarCell?>,
    cellSize: Dp,
    onOpen: (LocalDate) -> Unit,
) {
    val text = rememberChartText()

    fun Density.cellOf(index: Int): Rect {
        val size = cellSize.toPx()
        val gap = if (size > 16.dp.toPx()) 3.dp.toPx() else GAP.toPx()
        val x = size * (index / DAYS_OF_WEEK)
        val y = AXIS_HEIGHT.toPx() + size * (index % DAYS_OF_WEEK)
        return Rect(x, y, x + size - gap, y + size - gap)
    }
    val parts = ChartParts(
        count = cells.size,
        initial = cells
            .indexOfLast { it != null && it.level > 0 }
            .takeIf { it >= 0 }
            ?: cells.indexOfLast { it != null },
        tipOf = { cells[it]?.tip ?: ChartTip("", "", spoken = "") },
        boundsOf = { index, _ -> cellOf(index) },
        next = { index, direction ->
            // Filled column by column.
            when (direction) {
                FocusDirection.Left -> index - DAYS_OF_WEEK
                FocusDirection.Right -> index + DAYS_OF_WEEK
                FocusDirection.Up -> (index - 1).takeIf { index % DAYS_OF_WEEK > 0 }
                FocusDirection.Down -> (index + 1).takeIf { it % DAYS_OF_WEEK > 0 }
                else -> null
            }?.takeIf { it in cells.indices }
        },
        onOpen = { index -> cells[index]?.let { onOpen(it.date) } },
        isUsed = { index -> cells[index].let { it != null && !it.isFuture } },
        canOpen = { index -> cells[index].let { it != null && it.level > 0 } },
    )
    ChartPad(name, parts, height = AXIS_HEIGHT + cellSize * DAYS_OF_WEEK) { marked, _ ->
        cells.forEachIndexed { index, cell -> if (cell != null && !cell.isFuture) drawCell(cellOf(index), StatsColors.ofLevel(cell.level)) }
        val months = cells.withIndex().filter { (_, cell) -> cell?.date?.day == 1 }.map { (index, cell) ->
            cellOf(index).center.x to
                cell!!
                    .date.month.name
                    .take(3)
                    .lowercase()
                    .replaceFirstChar(Char::uppercase)
        }
        with(text) { writeRow(months, AXIS_HEIGHT.toPx() / 2 - 2.dp.toPx()) }
        marked?.let { outline(cellOf(it)) }
    }
}

/** From nothing to much, below cells that have no numbers. */
@Composable
internal fun AmountLegend(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier.padding(top = Space.xs).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(Space.xxs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val style = MaterialTheme.typography.labelSmall
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Text("Less", style = style, color = color)
        for (level in 0..MAX_LEVEL) {
            Box(Modifier.size(10.dp).background(StatsColors.ofLevel(level), RoundedCornerShape(2.dp)))
        }
        Text("More", style = style, color = color)
    }
}

private val TIMELINE_ROW = 40.dp
private val TIMELINE_LABEL = 40.dp

/** When everything of a day was played, with a line for each kind or person. */
@Composable
internal fun TimelineView(
    name: String,
    timeline: DayTimeline,
    onOpen: (StatsPlay) -> Unit,
    modifier: Modifier = Modifier,
) {
    val text = rememberChartText()
    val bars = remember(timeline) { timeline.rows.flatMapIndexed { row, line -> line.bars.map { row to it } } }

    fun Density.barOf(
        index: Int,
        size: Size,
    ): Rect {
        val (row, bar) = bars[index]
        val top = TIMELINE_ROW.toPx() * row
        val left = size.width * bar.start
        val right = maxOf(size.width * bar.end, left + 6.dp.toPx())
        return Rect(left, top + 6.dp.toPx(), right, top + TIMELINE_ROW.toPx() - 6.dp.toPx())
    }

    fun closestInRow(
        index: Int,
        row: Int,
    ): Int? = bars.indices.filter { bars[it].first == row }.minByOrNull { abs(bars[it].second.start - bars[index].second.start) }
    val parts = ChartParts(
        count = bars.size,
        initial = 0,
        tipOf = { bars[it].second.tip },
        boundsOf = { index, size -> barOf(index, size) },
        next = { index, direction ->
            val row = bars[index].first
            when (direction) {
                FocusDirection.Up -> closestInRow(index, row - 1)
                FocusDirection.Down -> closestInRow(index, row + 1)
                else -> nextInRow(index, bars.size, direction)?.takeIf { bars[it].first == row }
            }
        },
        onOpen = { onOpen(bars[it].second.play) },
    )
    Row(modifier.fillMaxWidth()) {
        Column(Modifier.width(TIMELINE_LABEL)) {
            timeline.rows.forEach { row ->
                Box(Modifier.height(TIMELINE_ROW).semantics { contentDescription = row.label }, contentAlignment = Alignment.CenterStart) {
                    val kind = row.kind
                    val user = row.user
                    if (user != null) {
                        Avatar(user, 28.dp)
                    } else if (kind != null) {
                        Icon(
                            imageVector = kind.icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }
        }
        ChartPad(name, parts, height = TIMELINE_ROW * timeline.rows.size + AXIS_HEIGHT, modifier = Modifier.weight(1f)) { marked, _ ->
            val bottom = size.height - AXIS_HEIGHT.toPx()
            timeline.ticks.forEach { tick ->
                val x = size.width * tick.position
                drawLine(StatsColors.line, Offset(x, 0f), Offset(x, bottom), 1.dp.toPx())
            }
            bars.forEachIndexed { index, (_, bar) ->
                val place = barOf(index, size)
                drawRoundRect(bar.play.kind.color, place.topLeft, place.size, CornerRadius(minOf(4.dp.toPx(), place.width / 2)))
            }
            with(text) { writeRow(timeline.ticks.map { size.width * it.position to it.label }, bottom + AXIS_HEIGHT.toPx() / 2) }
            marked?.let { outline(barOf(it, size)) }
        }
    }
}

/** Every episode as a square, in the color of how often it was finished. There is nothing more to open. */
@Composable
internal fun EpisodeSquares(
    season: StatsSeason,
    size: Dp,
    modifier: Modifier = Modifier,
) {
    val text = rememberChartText()
    val episodes = season.episodes
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val columns = (maxWidth / size).toInt().coerceAtLeast(1)
        val rows = (episodes.size + columns - 1) / columns

        fun Density.squareOf(index: Int): Rect {
            val side = size.toPx()
            val x = side * (index % columns)
            val y = side * (index / columns)
            return Rect(x, y, x + side - 3.dp.toPx(), y + side - 3.dp.toPx())
        }
        val parts = ChartParts(
            count = episodes.size,
            initial = episodes.indexOfLast { it.finished > 0 }.coerceAtLeast(0),
            tipOf = { index ->
                val episode = episodes[index]
                val title = listOf("S${season.season} E${episode.episode}", episode.title).filter(String::isNotEmpty)
                ChartTip(
                    value = finishedText(episode.finished),
                    label = title.joinToString(" · "),
                    spoken = "Season ${season.season}, episode ${episode.episode}: ${finishedText(episode.finished)}",
                )
            },
            boundsOf = { index, _ -> squareOf(index) },
            next = { index, direction -> nextInGrid(index, episodes.size, columns, direction) },
            onOpen = null,
        )
        ChartPad("Season ${season.season}", parts, height = size * rows) { marked, _ ->
            episodes.forEachIndexed { index, episode ->
                val place = squareOf(index)
                drawCell(place, StatsColors.ofTimes(episode.finished))
                with(text) { writeOn(place, "${episode.episode}", isDark = episode.finished > 1) }
            }
            marked?.let { outline(squareOf(it)) }
        }
    }
}

/** The time in each month, without any numbers. */
@Composable
internal fun Spark(
    values: List<Duration>,
    modifier: Modifier = Modifier,
) {
    val most = values.maxOrNull()?.takeIf { it > Duration.ZERO } ?: Duration.INFINITE
    Spacer(
        modifier.drawBehind {
            val width = size.width / values.size
            val gap = minOf(2.dp.toPx(), width / 3)
            values.forEachIndexed { index, value ->
                val height = (size.height * (value / most).toFloat()).coerceAtLeast(1.dp.toPx())
                drawRect(StatsColors.shows, Offset(width * index, size.height - height), Size(width - gap, height))
            }
        },
    )
}
