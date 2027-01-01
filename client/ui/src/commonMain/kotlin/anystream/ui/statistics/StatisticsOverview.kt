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

import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EmojiEvents
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsOverview
import anystream.models.api.StatsTop
import anystream.presentation.statistics.Highlight
import anystream.presentation.statistics.HighlightIcon
import anystream.presentation.statistics.StatsAction
import anystream.presentation.statistics.StatsContent
import anystream.presentation.statistics.StatsPageModel
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.calendarCells
import anystream.presentation.statistics.calendarTable
import anystream.presentation.statistics.columnChart
import anystream.presentation.statistics.difference
import anystream.presentation.statistics.figures
import anystream.presentation.statistics.genreBars
import anystream.presentation.statistics.headline
import anystream.presentation.statistics.heatCells
import anystream.presentation.statistics.hoursTable
import anystream.presentation.statistics.hoursText
import anystream.presentation.statistics.hoursTitle
import anystream.presentation.statistics.importedText
import anystream.presentation.statistics.items
import anystream.presentation.statistics.label
import anystream.presentation.statistics.stripPoints
import anystream.presentation.statistics.table
import anystream.presentation.statistics.text
import anystream.presentation.statistics.timeline
import anystream.presentation.statistics.toBars
import anystream.presentation.statistics.toDays
import anystream.presentation.statistics.toText
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.focusRing
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.windowSize
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun LazyListScope.overviewItems(
    model: StatsPageModel,
    content: StatsContent.Overview,
) {
    val overview = content.overview
    val filter = content.place.filter
    if (overview.total.plays == 0) {
        nothingItem(model)
        return
    }
    val day = (filter.range as? StatsRange.Day)?.date
    card(model, "time") { TimeCard(model, content) }
    if (day != null) {
        card(model, "plays") {
            StatsCard(StatsText.PLAYED_ON_THIS_DAY) { PlayList(overview.plays, model) }
        }
        return
    }
    val hasHours = overview.hours.any { it.isPositive() }
    if (hasHours || overview.genres.isNotEmpty()) {
        card(model, "hours") {
            CardRow(
                first = if (hasHours) ({ HoursCard(model, content, it) }) else null,
                second = if (overview.genres.isNotEmpty()) ({ GenresCard(model, content, it) }) else null,
            )
        }
    }
    if (overview.top.any { it.titles.isNotEmpty() }) card(model, "top") { TopCard(model, content) }
    val year = (filter.range as? StatsRange.Year)?.year
    if (year != null && overview.calendar.isNotEmpty()) {
        card(model, "calendar") {
            val cells = remember(overview, filter.measure) { overview.calendarCells(year, filter.measure, model.today) }
            val title = "Every day of $year"
            StatsCard(title, table = { cells.calendarTable() }) {
                CalendarView(title, cells, onOpen = { model.onAction(StatsAction.OpenRange(StatsRange.Day(it))) })
                AmountLegend()
            }
        }
    }
    val highlights = overview.highlights?.items(filter.range).orEmpty()
    if (highlights.isNotEmpty()) card(model, "highlights") { HighlightsCard(highlights, model.onAction) }
}

/** The most important number with its columns, or the timeline of a single day. */
@Composable
private fun TimeCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
) {
    val overview = content.overview
    val filter = content.place.filter
    val measure = filter.measure
    val isCompact = hasCompactCharts
    val today = model.today
    val day = (filter.range as? StatsRange.Day)?.date
    val chart = remember(overview, measure, isCompact, today) { overview.columnChart(measure, isCompact, today, filter.range) }
    val timeline = remember(overview, isCompact) {
        day?.let { overview.plays.timeline(it, byUser = model.isServer && filter.userId == null, isCompact) }
    }
    val title = overview.headline(measure)
    StatsCard(
        title = title,
        table = when {
            day == null -> ({ chart.table(measure, overview.unit) })
            timeline != null -> ({ overview.plays.table(model.isServer) })
            else -> null
        },
    ) {
        Numbers(overview, content, model)
        when {
            timeline != null -> {
                TimelineView(title, timeline, onOpen = { model.onAction(StatsAction.OpenPlay(it)) })
            }

            day == null -> {
                ColumnsView(
                    name = title,
                    chart = chart,
                    today = today,
                    onOpen = { model.onAction(StatsAction.OpenRange(it)) },
                    onSelect = { model.onAction(StatsAction.OpenRange(it)) },
                    height = if (LocalKeyFocus.current.isTelevision) 160.dp else 200.dp,
                )
            }
        }
        val first = model.options?.first
        val isLimited = filter.range != StatsRange.AllTime && day == null
        if (first != null && isLimited && model.hasLongHistory && !LocalKeyFocus.current.isTelevision) {
            HistoryStrip(overview, first, today, model.filter.range, onSelect = { model.onAction(StatsAction.SetRange(it)) })
        }
        if (overview.hasImported) model.options?.importedText()?.let { Hint(it) }
    }
}

@Composable
private fun Numbers(
    overview: StatsOverview,
    content: StatsContent.Overview,
    model: StatsPageModel,
) {
    val filter = content.place.filter
    val figures = remember(overview) { overview.figures() }
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(bottom = Space.m),
        horizontalArrangement = Arrangement.spacedBy(Space.l),
        verticalArrangement = Arrangement.spacedBy(Space.s),
        itemVerticalAlignment = Alignment.Bottom,
    ) {
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            Row(horizontalArrangement = Arrangement.spacedBy(Space.s)) {
                Text(
                    text = overview.total.text(filter.measure),
                    style = if (hasCompactCharts) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayMedium,
                    modifier = Modifier.alignByBaseline(),
                )
                val days = overview.total.time
                    .toDays()
                    ?.takeIf { filter.measure == StatsMeasure.TIME }
                if (days != null) {
                    Text(
                        text = days,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.alignByBaseline(),
                    )
                }
            }
            overview.difference(filter.measure, filter.range, model.today)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        figures.forEach { FigureItem(it) }
    }
}

@Composable
private fun HoursCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
    modifier: Modifier = Modifier,
) {
    val overview = content.overview
    val isCompact = hasCompactCharts
    val rows = remember(overview, isCompact) { overview.heatCells(if (isCompact) 2 else 1) }
    val title = overview.hoursTitle(model.isServer)
    StatsCard(
        title = title,
        modifier = modifier,
        table = { overview.hoursTable() },
    ) {
        HeatView(
            name = title,
            rows = rows,
            onOpen = { model.onAction(StatsAction.OpenHistory(content.place.filter.copy(hours = it.hours))) },
        )
        AmountLegend()
        remember(overview) { overview.hoursText() }?.let { Hint(it) }
    }
}

@Composable
private fun GenresCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
    modifier: Modifier = Modifier,
) {
    val filter = content.place.filter
    val bars = remember(content) { content.overview.genres.genreBars(filter.measure) }
    StatsCard(StatsText.GENRES, modifier, table = { bars.table("Genre", filter.measure) }) {
        BarList(bars, onOpen = { model.onAction(StatsAction.OpenTitles(filter.copy(genre = it))) })
    }
}

/** Five titles of each kind, next to each other where they fit. */
@Composable
private fun TopCard(
    model: StatsPageModel,
    content: StatsContent.Overview,
) {
    val filter = content.place.filter
    val lists = content.overview.top.filter { it.titles.isNotEmpty() }
    val columns = when (windowSize) {
        WindowSize.COMPACT -> 1
        WindowSize.LARGE -> 4
        else -> if (lists.size == 3) 3 else 2
    }
    StatsCard(
        title = StatsText.MOST_PLAYED,
        actions = { CardLink("All titles") { model.onAction(StatsAction.OpenTitles(filter)) } },
    ) {
        lists.chunked(columns).forEach { row ->
            Row(Modifier.padding(bottom = Space.xs), horizontalArrangement = Arrangement.spacedBy(Space.m)) {
                row.forEach { TopList(it, filter.measure, model.onAction, Modifier.weight(1f)) }
                // A single one would be too wide next to the row above.
                if (lists.size > columns) repeat(columns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun TopList(
    top: StatsTop,
    measure: StatsMeasure,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    // Every title is one, so only the time tells them apart.
    val shown = if (measure == StatsMeasure.TITLES) StatsMeasure.TIME else measure
    val bars = remember(top, shown) { top.titles.toBars(shown, { it }, { it.title }, { it.amount }) }
    Column(modifier) {
        top.kind?.let {
            Text(
                text = it.label,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = Space.xs).semantics { heading() },
            )
        }
        bars.forEach { bar ->
            val title = bar.key
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .keepsFocus()
                    .focusShape(Corners.small)
                    .clickable(role = Role.Button) { onAction(StatsAction.OpenTitle(title.id)) }
                    .padding(Space.xxs),
                horizontalArrangement = Arrangement.spacedBy(Space.s),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StatsPoster(title.id, title.kind, title.exists, width = 36.dp)
                Column(
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
                ) {
                    Text(bar.label, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Bar(bar.size, title.kind.color)
                    Text(bar.value, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

private val HighlightIcon.vector: ImageVector
    get() = when (this) {
        HighlightIcon.STREAK -> Icons.Rounded.LocalFireDepartment
        HighlightIcon.LONGEST_DAY -> Icons.Rounded.EmojiEvents
        HighlightIcon.BINGE -> Icons.Rounded.VideoLibrary
        HighlightIcon.AGAIN -> Icons.Rounded.Repeat
        HighlightIcon.FIRST -> Icons.Rounded.Flag
    }

@Composable
private fun HighlightsCard(
    highlights: List<Highlight>,
    onAction: (StatsAction) -> Unit,
) {
    val columns = when (windowSize) {
        WindowSize.COMPACT -> 1
        WindowSize.MEDIUM -> 2
        else -> 3
    }
    StatsCard(StatsText.HIGHLIGHTS) {
        highlights.chunked(columns).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(Space.xs)) {
                row.forEach { HighlightItem(it, onAction, Modifier.weight(1f)) }
                repeat(columns - row.size) { Box(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun HighlightItem(
    highlight: Highlight,
    onAction: (StatsAction) -> Unit,
    modifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .keepsFocus()
            .focusShape(Corners.small)
            .clickable(role = Role.Button) { onAction(highlight.action) }
            .heightIn(min = 48.dp)
            .padding(Space.xs),
        horizontalArrangement = Arrangement.spacedBy(Space.s),
    ) {
        Icon(highlight.icon.vector, contentDescription = null, tint = muted, modifier = Modifier.padding(top = 2.dp).size(20.dp))
        Column {
            Text(highlight.label, style = MaterialTheme.typography.bodySmall, color = muted)
            Text(highlight.value, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = highlight.detail,
                style = MaterialTheme.typography.bodySmall,
                color = muted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private val HANDLE_WIDTH = 24.dp
private const val KEY_STEP = 1
private const val LONG_KEY_STEP = 30

private enum class StripPart { START, END, WINDOW }

/** The days of a month, counted from [first]. */
internal fun monthDays(
    first: LocalDate,
    year: Int,
    month: Int,
): IntRange {
    val start = LocalDate(year, month, 1)
    return first.daysUntil(start).coerceAtLeast(0) until first.daysUntil(start.plus(1, DateTimeUnit.MONTH))
}

/** The whole history with a window for what is shown above it. The window and its ends can be moved. */
@Composable
private fun HistoryStrip(
    overview: StatsOverview,
    first: LocalDate,
    today: LocalDate,
    range: StatsRange,
    onSelect: (StatsRange) -> Unit,
) {
    val lastDay = first.daysUntil(today).coerceAtLeast(1)
    val days = range.days(today) ?: return
    val shown = first.daysUntil(days.start).coerceIn(0, lastDay)..first.daysUntil(days.endInclusive).coerceIn(0, lastDay)
    var dragged by remember(range) { mutableStateOf<IntRange?>(null) }
    val window = dragged ?: shown
    val currentWindow by rememberUpdatedState(window)

    fun rangeOf(window: IntRange) = StatsRange.of(first.plus(window.first, DateTimeUnit.DAY), first.plus(window.last, DateTimeUnit.DAY))

    fun select(window: IntRange) {
        dragged = window
        onSelect(rangeOf(window))
    }
    val currentSelect by rememberUpdatedState(::select)

    /** The ends can't pass each other, and the window keeps its length. */
    fun IntRange.moved(
        part: StripPart,
        by: Int,
    ): IntRange =
        when (part) {
            StripPart.START -> {
                (this.first + by).coerceIn(0, this.last)..this.last
            }

            StripPart.END -> {
                this.first..(this.last + by).coerceIn(this.first, lastDay)
            }

            StripPart.WINDOW -> {
                val step = by.coerceIn(-this.first, lastDay - this.last)
                (this.first + step)..(this.last + step)
            }
        }
    val points = remember(overview) { overview.months.zip(overview.stripPoints()) }
    Column(Modifier.padding(top = Space.m)) {
        BoxWithConstraints(Modifier.fillMaxWidth().height(48.dp)) {
            val width = maxWidth
            Box(
                Modifier
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .pointerInput(lastDay) {
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            val start = currentWindow

                            fun xOf(day: Int) = size.width * day / lastDay.toFloat()
                            val x = down.position.x
                            val toStart = abs(x - xOf(start.first))
                            val toEnd = abs(x - xOf(start.last))
                            val reach = HANDLE_WIDTH.toPx()
                            val part = when {
                                toStart <= reach && (toStart < toEnd || x < xOf(start.first)) -> StripPart.START
                                toEnd <= reach -> StripPart.END
                                else -> StripPart.WINDOW
                            }
                            val drag = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ -> change.consume() }
                            if (drag == null) {
                                val isTap = currentEvent.changes.any { it.id == down.id && it.changedToUp() }
                                val day = (x / size.width * lastDay).roundToInt()
                                // Beside the window, which then has its middle there.
                                if (isTap && day !in start) {
                                    currentSelect(start.moved(StripPart.WINDOW, day - (start.first + start.last) / 2))
                                }
                                return@awaitEachGesture
                            }

                            fun move(to: Float) {
                                dragged = start.moved(part, ((to - x) / size.width * lastDay).roundToInt())
                            }
                            move(drag.position.x)
                            val isReleased = horizontalDrag(drag.id) { change ->
                                move(change.position.x)
                                change.consume()
                            }
                            if (isReleased) currentSelect(currentWindow) else dragged = null
                        }
                    }.drawBehind {
                        points.forEach { (month, height) ->
                            val span = monthDays(first, month.year, month.month)
                            val next = span.last + 1
                            val left = size.width * span.first / lastDay
                            val right = (size.width * next.coerceAtMost(lastDay) / lastDay - 1.dp.toPx()).coerceAtLeast(left + 1f)
                            val top = size.height * (1 - height)
                            val isInside = span.last >= window.first && span.first <= window.last
                            val color = if (isInside) StatsColors.shows else StatsColors.muted
                            drawRect(color, Offset(left, top), Size(right - left, size.height - top))
                        }
                        val start = size.width * window.first / lastDay
                        val end = size.width * window.last / lastDay
                        drawRect(StatsColors.marked, Offset(start, 0f), Size((end - start).coerceAtLeast(2f), size.height))
                        listOf(start, end).forEach { x -> drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx()) }
                    },
            )
            listOf(StripPart.START, StripPart.END).forEach { part ->
                val day = if (part == StripPart.START) window.first else window.last
                StripHandle(
                    label = if (part == StripPart.START) "Start" else "End",
                    date = first.plus(day, DateTimeUnit.DAY),
                    day = day,
                    last = lastDay,
                    onMove = { select(window.moved(part, it)) },
                    modifier = Modifier.offset(x = width * (day / lastDay.toFloat()) - HANDLE_WIDTH / 2),
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.xxs), horizontalArrangement = Arrangement.SpaceBetween) {
            val style = MaterialTheme.typography.labelSmall
            val color = MaterialTheme.colorScheme.onSurfaceVariant
            Text(first.toText(), style = style, color = color)
            Text(rangeOf(window).label, style = style)
            Text("Today", style = style, color = color)
        }
    }
}

/** An end of the window for keys and screen readers, it is touched through the whole strip. */
@Composable
private fun StripHandle(
    label: String,
    date: LocalDate,
    day: Int,
    last: Int,
    onMove: (days: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier
            .width(HANDLE_WIDTH)
            .fillMaxHeight()
            .keepsFocus()
            .focusRing(Corners.small)
            .onKeyEvent { event ->
                val direction = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    else -> return@onKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown) onMove(direction * if (event.isShiftPressed) LONG_KEY_STEP else KEY_STEP)
                true
            }.focusable()
            .semantics {
                contentDescription = "$label of the time"
                stateDescription = date.toText()
                progressBarRangeInfo = ProgressBarRangeInfo(day.toFloat(), 0f..last.toFloat())
                setProgress { value ->
                    onMove(value.roundToInt() - day)
                    true
                }
            },
    )
}
