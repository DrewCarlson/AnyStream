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
package anystream.screens.statistics

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.components.IconButton
import anystream.components.activity.BiIcon
import anystream.models.api.StatsKind
import anystream.models.api.StatsMethod
import anystream.models.api.StatsMonth
import anystream.presentation.statistics.BarRow
import anystream.presentation.statistics.CalendarCell
import anystream.presentation.statistics.ChartTip
import anystream.presentation.statistics.Column
import anystream.presentation.statistics.ColumnChart
import anystream.presentation.statistics.HeatCell
import anystream.presentation.statistics.MAX_LEVEL
import anystream.presentation.statistics.StatsFigure
import anystream.presentation.statistics.StatsRange
import anystream.presentation.statistics.StatsText
import anystream.presentation.statistics.TableModel
import anystream.presentation.statistics.datesText
import anystream.presentation.statistics.label
import anystream.presentation.statistics.rangeOfColumns
import anystream.presentation.statistics.toPercent
import anystream.presentation.statistics.toText
import kotlinx.browser.window
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.daysUntil
import kotlinx.datetime.minus
import kotlinx.datetime.plus
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.Scope
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.scope
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.bottom
import org.jetbrains.compose.web.css.height
import org.jetbrains.compose.web.css.left
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.right
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.B
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.DDescription
import org.jetbrains.compose.web.dom.DList
import org.jetbrains.compose.web.dom.DTerm
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Header
import org.jetbrains.compose.web.dom.I
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Small
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Table
import org.jetbrains.compose.web.dom.Tbody
import org.jetbrains.compose.web.dom.Td
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Th
import org.jetbrains.compose.web.dom.Thead
import org.jetbrains.compose.web.dom.Tr
import org.jetbrains.compose.web.dom.Ul
import org.w3c.dom.Element
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToInt

/** The heading of a card, for [StatisticsFocus]. */
internal const val CARD = "data-card"

/** In pixels, less than that is only a click. */
private const val DRAG_START = 6

/**
 * A part of the statistics.
 *
 * @param cardId unique on the page.
 * @param table the values of the chart in [content], which are shown instead of it.
 */
@Composable
internal fun StatsCard(
    cardId: String,
    title: String,
    isWide: Boolean = false,
    detail: String? = null,
    table: (() -> TableModel)? = null,
    actions: @Composable () -> Unit = {},
    content: @Composable () -> Unit,
) {
    var isTable by remember { mutableStateOf(false) }
    val titleId = "stats-$cardId"
    Section({
        classes("as-stats-card")
        if (isWide) classes("is-wide")
        attr("aria-labelledby", titleId)
        attr(CARD, cardId)
    }) {
        Header {
            H3({ id(titleId) }) { Text(title) }
            if (detail != null) Span({ classes("as-stats-detail") }) { Text(detail) }
            Div({ classes("as-stats-card-actions") }) {
                actions()
                if (table != null) {
                    IconButton(
                        icon = if (isTable) "bi-bar-chart" else "bi-table",
                        label = if (isTable) StatsText.SHOW_AS_CHART else StatsText.SHOW_AS_TABLE,
                        attrs = { attr("aria-describedby", titleId) },
                    ) { isTable = !isTable }
                }
            }
        }
        if (isTable && table != null) StatsTable(table(), titleId) else content()
    }
}

@Composable
private fun StatsTable(
    model: TableModel,
    titleId: String,
) {
    Div({
        classes("as-stats-table")
        // Scrolls, also with the keyboard.
        tabIndex(0)
        attr("role", "region")
        attr("aria-labelledby", titleId)
    }) {
        Table {
            Thead { Tr { model.headers.forEach { Th({ scope(Scope.Col) }) { Text(it) } } } }
            Tbody {
                model.rows.forEach { row ->
                    Tr {
                        row.forEachIndexed { index, value ->
                            if (index == 0) Th({ scope(Scope.Row) }) { Text(value) } else Td { Text(value) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun StatsFigures(figures: List<StatsFigure>) {
    DList({ classes("as-stats-figures") }) {
        figures.forEach { figure ->
            Div {
                DTerm { Text(figure.label) }
                DDescription {
                    Text(figure.value)
                    figure.before?.let { before -> Small { Text("before $before") } }
                }
            }
        }
    }
}

/** @param beforeText what the lines above the columns are, null without them. */
@Composable
internal fun StatsLegend(
    kinds: List<StatsKind>,
    beforeText: String? = null,
) {
    if (kinds.size < 2 && beforeText == null) return
    Div({ classes("as-stats-legend") }) {
        if (kinds.size > 1) {
            kinds.forEach { kind ->
                Span {
                    I({ classes(kind.colorClass) })
                    Text(kind.label)
                }
            }
        }
        if (beforeText != null) {
            Span {
                I({ classes(null.colorClass) })
                Text(beforeText.replaceFirstChar(Char::uppercase))
            }
        }
    }
}

/** Several columns that are selected with the mouse. */
private class ColumnSelection {
    var columns by mutableStateOf<IntRange?>(null)

    /** The click at the end isn't meant for the column below the mouse. */
    var hasJustEnded = false
    var cancel: () -> Unit = {}

    fun start(
        clientX: Double,
        columnAt: (Double) -> Int,
        onChange: (columns: IntRange, clientX: Double) -> Unit,
        onEnd: (IntRange?) -> Unit,
    ) {
        val first = columnAt(clientX)
        cancel = followPointer(
            onMove = { x ->
                if (columns != null || abs(x - clientX) > DRAG_START) {
                    val last = columnAt(x)
                    val selected = minOf(first, last)..maxOf(first, last)
                    columns = selected
                    onChange(selected, x)
                }
            },
            onEnd = { isCancelled ->
                val selected = columns
                columns = null
                if (selected != null) {
                    hasJustEnded = true
                    window.setTimeout({ hasJustEnded = false }, 0)
                    onEnd(selected.takeUnless { isCancelled })
                }
            },
        )
    }
}

/**
 * Columns over the time. Each opens its time, and dragging over several of them opens all.
 *
 * @param name what it shows, for screen readers.
 */
@Composable
internal fun StatsColumns(
    chart: ColumnChart,
    chartId: String,
    name: String,
    today: LocalDate,
    isLow: Boolean = false,
    onOpen: (StatsRange) -> Unit,
) {
    val tips = LocalChartTips.current
    val keys = rememberChartKeys(IN_A_ROW)
    val selection = remember { ColumnSelection() }
    val currentChart by rememberUpdatedState(chart)
    val currentOnOpen by rememberUpdatedState(onOpen)
    DisposableEffect(Unit) {
        onDispose {
            selection.cancel()
            tips.isSelecting = false
        }
    }

    fun rangeOf(columns: IntRange): StatsRange {
        val all = currentChart.columns
        if (columns.first == columns.last) return all[columns.first].range
        return rangeOfColumns(all[columns.first], all[columns.last], today)
    }

    fun startSelection(
        plot: Element,
        clientX: Double,
    ) {
        val lastColumn = currentChart.columns.indexOfLast { !it.isFuture }
        if (lastColumn < 0) return
        selection.start(
            clientX = clientX,
            columnAt = { x -> floor(plot.shareAt(x) * currentChart.columns.size).toInt().coerceIn(0, lastColumn) },
            onChange = { columns, x ->
                tips.isSelecting = true
                tips.showAt(plot, ChartTip(rangeOf(columns).label, "", spoken = ""), x)
            },
            onEnd = { columns ->
                tips.isSelecting = false
                tips.hide()
                if (columns != null) currentOnOpen(rangeOf(columns))
            },
        )
    }
    val yearStarts = chart.years
        .drop(1)
        .map { it.firstColumn }
        .toSet()
    Div({
        classes("as-stats-chart")
        if (isLow) classes("is-low")
        attr("role", "group")
        attr("aria-label", name)
    }) {
        Div({
            classes("as-stats-axis")
            attr("aria-hidden", "true")
        }) {
            chart.scale.ticks.forEach { tick -> Span({ style { bottom((tick.position * 100).percent) } }) { Text(tick.label) } }
        }
        Div({
            classes("as-stats-plot")
            keys.attach(this)
            addEventListener("pointerdown") { event ->
                val pointer = event.nativeEvent.asDynamic()
                // With a finger it would keep the page from scrolling.
                if (pointer.pointerType != "touch" && pointer.button == 0) {
                    startSelection(event.currentTarget as Element, pointer.clientX.unsafeCast<Double>())
                }
            }
        }) {
            chart.scale.ticks.forEach { tick ->
                Div({
                    classes("as-stats-gridline")
                    style { bottom((tick.position * 100).percent) }
                })
            }
            chart.columns.forEachIndexed { index, column ->
                key(column.range) {
                    StatsColumn(column, "$chartId-${column.range}", startsYear = index in yearStarts) {
                        if (!selection.hasJustEnded) currentOnOpen(column.range)
                    }
                }
            }
            SelectedColumns(selection, chart.columns.size)
        }
        TimeAxis(chart, chartId, onOpen)
    }
}

@Composable
private fun StatsColumn(
    column: Column,
    columnKey: String,
    startsYear: Boolean,
    onOpen: () -> Unit,
) {
    val tips = LocalChartTips.current
    Button({
        classes("as-stats-column")
        if (startsYear) classes("starts-year")
        chartMark(tips, columnKey, column.tip, canOpen = column.canOpen, onOpen = onOpen)
        if (column.isFuture) disabled()
    }) {
        Span({ classes("as-stats-stack") }) {
            // The first one is at the bottom.
            column.parts.asReversed().forEach { part ->
                I({
                    classes((part.kind ?: StatsKind.SHOWS).colorClass)
                    style { height((part.size * 100).percent) }
                })
            }
        }
        column.before?.let { before ->
            Span({
                classes("as-stats-before-line")
                style { bottom((before * 100).percent) }
            })
        }
    }
}

@Composable
private fun SelectedColumns(
    selection: ColumnSelection,
    count: Int,
) {
    val columns = selection.columns ?: return
    Div({
        classes("as-stats-selection")
        style {
            left((columns.first * 100.0 / count).percent)
            width(((columns.last - columns.first + 1) * 100.0 / count).percent)
        }
    })
}

/** The names of the columns, or their years. Those can be pressed too. */
@Composable
private fun TimeAxis(
    chart: ColumnChart,
    chartId: String,
    onOpen: (StatsRange) -> Unit,
) {
    if (chart.years.isEmpty()) {
        Div({
            classes("as-stats-times")
            attr("aria-hidden", "true")
        }) { chart.columns.forEach { column -> Span { column.axisLabel?.let { Text(it) } } } }
        return
    }
    Div({ classes("as-stats-times") }) {
        chart.years.forEach { year ->
            key(year.label) {
                Button({
                    classes("as-stats-year")
                    type(ButtonType.Button)
                    attr(KEY, "$chartId-year-${year.label}")
                    attr("aria-label", listOfNotNull(year.label, year.value).joinToString())
                    style { property("flex-grow", year.columnCount) }
                    onClick { onOpen(year.range) }
                }) {
                    B { Text(year.label) }
                    // A year that has just begun has no room for it.
                    year.value?.let { value -> Small { Text(value) } }
                }
            }
        }
    }
}

private enum class StripPart { START, END, WINDOW }

private const val STRIP_PART = "data-strip"
private const val LARGE_STEP = 30

/** A single day is shown without the strip, which would then be gone in the middle of a change. */
private const val FEWEST_DAYS = 2

/**
 * The whole history, with the time that is shown as a window that can be moved and resized.
 *
 * @param points how much was played in each of the [months], from 0 to 1.
 */
@Composable
internal fun StatsStrip(
    months: List<StatsMonth>,
    points: List<Float>,
    firstDay: LocalDate,
    today: LocalDate,
    range: ClosedRange<LocalDate>,
    onChange: (StatsRange) -> Unit,
) {
    val dayCount = firstDay.daysUntil(today) + 1
    var moved by remember { mutableStateOf<IntRange?>(null) }
    val currentOnChange by rememberUpdatedState(onChange)
    var cancel by remember { mutableStateOf({}) }
    // The click at the end of it isn't meant for what is beside the window.
    var hasJustMoved by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { cancel() } }
    val start = firstDay.daysUntil(range.start).coerceIn(0, dayCount - 1)
    val days = start..firstDay.daysUntil(range.endInclusive).coerceIn(start, dayCount - 1)
    val shown = moved ?: days

    fun dayAt(index: Int): LocalDate = firstDay.plus(index, DateTimeUnit.DAY)

    fun change(other: IntRange) {
        if (other != days) currentOnChange(StatsRange.of(dayAt(other.first), dayAt(other.last)))
    }

    fun IntRange.moveBy(
        part: StripPart,
        count: Int,
    ): IntRange =
        when (part) {
            StripPart.START -> (first + count).coerceIn(0, maxOf(0, last - FEWEST_DAYS + 1))..last
            StripPart.END -> first..(last + count).coerceIn(minOf(dayCount - 1, first + FEWEST_DAYS - 1), dayCount - 1)
            StripPart.WINDOW -> count.coerceIn(-first, dayCount - 1 - last).let { first + it..last + it }
        }

    fun dayOf(
        strip: Element,
        clientX: Double,
    ): Int = (strip.shareAt(clientX) * dayCount).toInt()

    fun startMove(
        strip: Element,
        part: StripPart,
        clientX: Double,
    ) {
        val from = dayOf(strip, clientX)
        cancel = followPointer(
            onMove = { x -> moved = days.moveBy(part, dayOf(strip, x) - from) },
            onEnd = { isCancelled ->
                val last = moved
                moved = null
                hasJustMoved = last != null
                window.setTimeout({ hasJustMoved = false }, 0)
                if (last != null && !isCancelled) change(last)
            },
        )
    }
    Div({
        classes("as-stats-strip")
        addEventListener("pointerdown") { event ->
            val pointer = event.nativeEvent.asDynamic()
            val part = (event.target as? Element)?.closest("[$STRIP_PART]")?.getAttribute(STRIP_PART)
            if (part != null && pointer.button == 0) {
                startMove(event.currentTarget as Element, StripPart.valueOf(part), pointer.clientX.unsafeCast<Double>())
            }
        }
        onClick { event ->
            if (hasJustMoved || (event.target as? Element)?.closest("[$STRIP_PART]") != null) return@onClick
            val day = dayOf(event.currentTarget as Element, event.clientX.toDouble())
            change(days.moveBy(StripPart.WINDOW, day - (days.first + days.last) / 2))
        }
    }) {
        Div({
            classes("as-stats-strip-months")
            attr("aria-hidden", "true")
        }) {
            months.forEachIndexed { index, month ->
                val begin = LocalDate(month.year, month.month, 1)
                val end = begin.plus(1, DateTimeUnit.MONTH).minus(1, DateTimeUnit.DAY)
                Span({
                    style {
                        property("flex-grow", maxOf(begin, firstDay).daysUntil(minOf(end, today)) + 1)
                        height(((points.getOrNull(index) ?: 0f) * 100).percent)
                    }
                })
            }
        }
        Div({
            classes("as-stats-strip-window")
            attr(STRIP_PART, StripPart.WINDOW.name)
            style {
                left((shown.first * 100.0 / dayCount).percent)
                right(((dayCount - 1 - shown.last) * 100.0 / dayCount).percent)
            }
        }) {
            listOf(StripPart.START to shown.first, StripPart.END to shown.last).forEach { (part, day) ->
                Button({
                    type(ButtonType.Button)
                    attr(STRIP_PART, part.name)
                    attr("role", "slider")
                    attr("aria-label", if (part == StripPart.START) "Start" else "End")
                    attr("aria-valuemin", "0")
                    attr("aria-valuemax", "${dayCount - 1}")
                    attr("aria-valuenow", "$day")
                    attr("aria-valuetext", dayAt(day).toText())
                    onKeyDown { event ->
                        val step = if (event.shiftKey) LARGE_STEP else 1
                        val count = when (event.key) {
                            "ArrowLeft", "ArrowDown" -> -step
                            "ArrowRight", "ArrowUp" -> step
                            else -> return@onKeyDown
                        }
                        event.preventDefault()
                        change(days.moveBy(part, count))
                    }
                })
            }
        }
        if (moved != null) {
            Span({
                classes("as-stats-strip-label")
                attr("aria-hidden", "true")
            }) { Text(datesText(dayAt(shown.first), dayAt(shown.last))) }
        }
        (firstDay.year + 1..today.year).forEach { year ->
            Span({
                classes("as-stats-strip-year")
                attr("aria-hidden", "true")
                style { left((firstDay.daysUntil(LocalDate(year, 1, 1)) * 100.0 / dayCount).percent) }
            }) { Text("$year") }
        }
    }
}

private const val HOURS_OF_DAY = 24

/** Weekdays and hours. [weekdays] are their short names from Monday on. */
@Composable
internal fun StatsHeat(
    cells: List<List<HeatCell>>,
    weekdays: List<String>,
    name: String,
    onOpen: (HeatCell) -> Unit,
) {
    val tips = LocalChartTips.current
    val hourCount = cells.firstOrNull()?.size ?: return
    val length = HOURS_OF_DAY / hourCount
    val keys = rememberChartKeys(remember(hourCount) { inRowsOf(hourCount) })
    val busiest = remember(cells) { cells.flatten().maxByOrNull { it.time } }
    Div({
        classes("as-stats-heat")
        attr("role", "group")
        attr("aria-label", name)
        style { property("--as-stats-hours", hourCount) }
        keys.attach(this)
    }) {
        cells.forEachIndexed { weekday, row ->
            Span({
                classes("as-stats-heat-label")
                attr("aria-hidden", "true")
            }) { Text(weekdays.getOrElse(weekday) { "" }) }
            row.forEach { cell ->
                Button({
                    classes(levelClass(cell.level))
                    chartMark(tips, "hours-$weekday-${cell.hours.hour}", cell.tip, isFirst = cell == busiest, canOpen = cell.level > 0) {
                        onOpen(cell)
                    }
                })
            }
        }
        Span()
        repeat(hourCount) { index ->
            val hour = index * length
            Span({
                classes("as-stats-heat-label")
                attr("aria-hidden", "true")
            }) { if (index % (if (length == 1) 3 else 2) == 0) Text(hour.toString().padStart(2, '0')) }
        }
    }
    LevelLegend()
}

@Composable
private fun LevelLegend() {
    Div({
        classes("as-stats-levels")
        attr("aria-hidden", "true")
    }) {
        Text("Less")
        (0..MAX_LEVEL).forEach { I({ classes(levelClass(it)) }) }
        Text("More")
    }
}

private const val DAYS_OF_WEEK = 7

/** Every day of a year in columns of a week. */
@Composable
internal fun StatsCalendar(
    cells: List<CalendarCell?>,
    name: String,
    onOpen: (LocalDate) -> Unit,
) {
    val tips = LocalChartTips.current
    val keys = rememberChartKeys(remember { inColumnsOf(DAYS_OF_WEEK) })
    val weekCount = (cells.size + DAYS_OF_WEEK - 1) / DAYS_OF_WEEK
    val lastDay = cells.lastOrNull { it != null && !it.isFuture }
    Div({ classes("as-stats-calendar") }) {
        Div({
            classes("as-stats-days")
            attr("role", "group")
            attr("aria-label", name)
            keys.attach(this)
        }) {
            cells.forEach { cell ->
                if (cell == null || cell.isFuture) {
                    Span()
                } else {
                    key(cell.date) {
                        Button({
                            classes(levelClass(cell.level))
                            chartMark(tips, "day-${cell.date}", cell.tip, isFirst = cell == lastDay, canOpen = cell.level > 0) {
                                onOpen(cell.date)
                            }
                        })
                    }
                }
            }
        }
        Div({
            classes("as-stats-months")
            attr("aria-hidden", "true")
        }) {
            cells.forEachIndexed { index, cell ->
                if (cell?.date?.day == 1) {
                    // The first week that is all in this month.
                    val week = (index + DAYS_OF_WEEK - 1) / DAYS_OF_WEEK
                    Span({ style { left((week * 100.0 / weekCount).percent) } }) { Text(cell.date.shortMonthName) }
                }
            }
        }
    }
}

internal val LocalDate.shortMonthName: String
    get() = month.name
        .take(3)
        .lowercase()
        .replaceFirstChar(Char::uppercase)

/**
 * Values that are compared by the length of a bar.
 *
 * @param listId unique on the page.
 * @param onOpen null when there is nothing behind them.
 */
@Composable
internal fun <T> StatsBars(
    rows: List<BarRow<T>>,
    listId: String,
    leading: @Composable (T) -> Unit = {},
    onOpen: ((T) -> Unit)?,
) {
    Ul({ classes("as-stats-bars") }) {
        rows.forEachIndexed { index, row ->
            key(index, row.label) {
                Li {
                    val content = @Composable {
                        Span({ classes("as-stats-bar-label") }) {
                            leading(row.key)
                            Span { Text(row.label) }
                        }
                        Span({ classes("as-stats-bar-track") }) { I({ style { width((row.size * 100).percent) } }) }
                        Span({ classes("as-stats-bar-value") }) { Text(row.value) }
                    }
                    if (onOpen == null) {
                        Div({ classes("as-stats-bar-row") }) { content() }
                    } else {
                        Button({
                            classes("as-stats-bar-row")
                            type(ButtonType.Button)
                            attr(KEY, "$listId-${row.label}")
                            onClick { onOpen(row.key) }
                        }) { content() }
                    }
                }
            }
        }
    }
}

private val StatsMethod.colorClass: String
    get() = when (this) {
        StatsMethod.DIRECT -> "as-stats-direct"
        StatsMethod.STREAM -> "as-stats-stream"
        StatsMethod.TRANSCODE -> "as-stats-transcode"
    }

/** How it was played as parts of one bar. */
@Composable
internal fun StatsMethods(
    rows: List<BarRow<StatsMethod>>,
    onOpen: (StatsMethod) -> Unit,
) {
    val tips = LocalChartTips.current
    val used = rows.filter { it.share > 0 }
    Div({ classes("as-stats-methods") }) {
        used.forEach { row ->
            key(row.key) {
                val share = row.share.toPercent()
                val tip = ChartTip(share, "${row.label} · ${row.value}", spoken = "${row.label}, $share, ${row.value}")
                Button({
                    classes(row.key.colorClass)
                    style { property("flex-grow", (row.share * 1000).roundToInt().coerceAtLeast(1)) }
                    chartMark(tips, "method-${row.key}", tip) { onOpen(row.key) }
                })
            }
        }
    }
    Div({ classes("as-stats-legend") }) {
        rows.forEach { row ->
            Span {
                I({ classes(row.key.colorClass) })
                Text("${row.label} ${row.share.toPercent()}")
            }
        }
    }
}

/** Where there is no poster. */
internal val StatsKind?.icon: String
    get() = when (this) {
        StatsKind.SHOWS -> "bi-tv"
        StatsKind.MOVIES, null -> "bi-film"
        StatsKind.MUSIC -> "bi-music-note-beamed"
        StatsKind.AUDIOBOOKS -> "bi-headphones"
    }

/** A remark below or above a chart. */
@Composable
internal fun StatsNote(text: String) {
    Div({ classes("as-stats-note") }) {
        BiIcon("bi-info-circle")
        Span { Text(text) }
    }
}
