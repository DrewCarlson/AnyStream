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
package anystream.presentation.statistics

import anystream.models.UserPublic
import anystream.models.api.StatsAmount
import anystream.models.api.StatsBucket
import anystream.models.api.StatsGenre
import anystream.models.api.StatsHours
import anystream.models.api.StatsKind
import anystream.models.api.StatsLibrary
import anystream.models.api.StatsMeasure
import anystream.models.api.StatsMethod
import anystream.models.api.StatsOverview
import anystream.models.api.StatsPeople
import anystream.models.api.StatsPlay
import anystream.models.api.StatsPlayback
import anystream.models.api.StatsReason
import anystream.models.api.StatsReview
import anystream.models.api.StatsTitle
import anystream.models.api.StatsUnit
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.TimeZoneContext
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** What the box at a part of a chart says. */
data class ChartTip(
    /** The most important, like "3 hr 20 min". */
    val value: String,
    /** What it is about, like "December 2025". */
    val label: String,
    val rows: List<TipRow> = emptyList(),
    /** Everything in one text for screen readers. */
    val spoken: String,
)

data class TipRow(
    /** Null for the time before. */
    val kind: StatsKind?,
    val label: String,
    val value: String,
)

/** The same values as a chart, the first column names the row. */
data class TableModel(
    val headers: List<String>,
    val rows: List<List<String>>,
)

/** @param top the value at the upper end, in minutes for times. */
data class AxisScale(
    val top: Double,
    val ticks: List<AxisTick>,
)

data class AxisTick(
    /** From 0 at the lower end to 1 at the [AxisScale.top]. */
    val position: Float,
    val label: String,
)

private val NICE_STEPS = listOf(1.0, 1.2, 1.6, 2.0, 2.4, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0)

/** Without rounding errors like in 2.4000000000000004. */
private const val PRECISION = 1e-9

private fun niceTop(value: Double): Double {
    if (value <= 0) return 1.0
    val power = 10.0.pow(floor(log10(value)))
    return NICE_STEPS.first { value / power <= it + PRECISION } * power
}

/** @param values times are in minutes, as from [value]. */
fun axisScale(
    values: List<Double>,
    measure: StatsMeasure,
): AxisScale {
    val most = values.maxOrNull() ?: 0.0
    if (measure != StatsMeasure.TIME) {
        // Half a play makes no sense.
        val top = niceTop(most).let { if (it < 10) ceil(it / 2) * 2 else it }.coerceAtLeast(2.0)
        return AxisScale(top, listOf(1f, 0.5f).map { AxisTick(it, (top * it).toLong().toNumber()) })
    }
    val isMinutes = most <= 60
    val top = if (isMinutes) niceTop(most).coerceAtLeast(2.0) else niceTop(most / 60)
    val unit = if (isMinutes) "min" else "hr"
    return AxisScale(
        top = if (isMinutes) top else top * 60,
        ticks = listOf(1f, 0.5f).map { AxisTick(it, "${(top * it).toShortNumber()} $unit") },
    )
}

private fun Double.toShortNumber(): String {
    val tenths = (this * 10 + 0.5).toLong()
    val whole = (tenths / 10).toNumber()
    return if (tenths % 10 == 0L) whole else "$whole.${tenths % 10}"
}

/** @param years below the columns, empty when they have a label themselves. */
data class ColumnChart(
    val columns: List<Column>,
    val scale: AxisScale,
    val years: List<ColumnGroup> = emptyList(),
    /** For the legend, a single one needs none. */
    val kinds: List<StatsKind> = emptyList(),
    /** What the lines above the columns are. */
    val beforeLabel: String = "Before",
)

data class Column(
    /** Where it leads. */
    val range: StatsRange,
    /** The first is at the bottom. */
    val parts: List<Part>,
    /** The height of the line for the time before, null without one. */
    val before: Float?,
    val label: String,
    /** Null where there is no place for it. */
    val axisLabel: String?,
    val tip: ChartTip,
    /** Whether it hasn't come yet, then it can't be opened. */
    val isFuture: Boolean = false,
) {
    /** Whether there is anything to see when it is opened. */
    val canOpen: Boolean get() = !isFuture && parts.isNotEmpty()
}

/** @param size compared to the top of the scale. */
data class Part(
    /** Null when everything is one series. */
    val kind: StatsKind?,
    val size: Float,
)

data class ColumnGroup(
    val range: StatsRange,
    val label: String,
    /** Null when it isn't known. */
    val value: String?,
    val firstColumn: Int,
    val columnCount: Int,
)

/** From this many months on only the years have names. */
private const val MONTHS_WITH_NAMES = 14
private const val SPARSE_DAYS = 5
private const val DAYS_OF_WEEK = 7
private const val DAYS_WITH_NUMBERS = 31

/** The kinds that something was played of, in their order. */
fun StatsOverview.usedKinds(): List<StatsKind> = buckets.usedKinds()

private fun List<StatsBucket>.usedKinds(): List<StatsKind> =
    StatsKind.entries.filter { kind -> any { it.amounts[kind].let { amount -> amount != null && amount.plays > 0 } } }

/**
 * @param range what they are about, which cuts off the first and last column.
 * @param isCompact on phones and TVs, where fewer labels fit.
 */
fun StatsOverview.columnChart(
    measure: StatsMeasure,
    isCompact: Boolean,
    today: LocalDate,
    range: StatsRange = StatsRange.AllTime,
): ColumnChart = columnChart(buckets, unit, measure, isCompact, today, range, years.associate { it.year to it.amount }, beforeRange = range)

fun StatsTitle.columnChart(
    measure: StatsMeasure,
    isCompact: Boolean,
    today: LocalDate,
    range: StatsRange = StatsRange.AllTime,
): ColumnChart = columnChart(buckets, unit, measure, isCompact, today, range, years = emptyMap(), beforeRange = null)

private fun columnChart(
    buckets: List<StatsBucket>,
    unit: StatsUnit?,
    measure: StatsMeasure,
    isCompact: Boolean,
    today: LocalDate,
    range: StatsRange,
    years: Map<Int, StatsAmount>,
    beforeRange: StatsRange?,
): ColumnChart {
    val kinds = buckets.usedKinds()
    val scale = axisScale(buckets.flatMap { listOfNotNull(it.total.value(measure), it.before?.value(measure)) }, measure)
    val hasYears = buckets.hasYears(unit)
    val beforeLabel = beforeRange?.beforeText(today)?.replaceFirstChar(Char::uppercase) ?: "Before"
    val columns = buckets.mapIndexed { index, bucket ->
        val label = bucket.label(unit)
        val rows = kinds.takeIf { it.size > 1 }.orEmpty().mapNotNull { kind ->
            bucket.amounts[kind]?.takeIf { it.plays > 0 }?.let { kind to it }
        }
        val before = bucket.before
        Column(
            range = bucket.range(unit, range),
            parts = kinds.mapNotNull { kind ->
                val size = (bucket.amounts[kind]?.value(measure) ?: 0.0) / scale.top
                if (size > 0) Part(kind, size.toFloat()) else null
            },
            before = before?.takeIf { it.plays > 0 }?.let { (it.value(measure) / scale.top).toFloat() },
            label = label,
            axisLabel = if (hasYears) null else bucket.axisLabel(unit, index, buckets.size, isCompact),
            tip = ChartTip(
                value = bucket.total.text(measure),
                label = label,
                rows = rows.map { (kind, amount) -> TipRow(kind, kind.label, amount.text(measure)) } +
                    listOfNotNull(before?.let { TipRow(null, beforeLabel, it.text(measure)) }),
                spoken = (
                    listOf("$label, ${bucket.total.spoken(measure)}") +
                        listOfNotNull(
                            rows
                                .joinToString { (kind, amount) -> "${kind.label} ${amount.spoken(measure)}" }
                                .ifEmpty { null },
                            before?.let { "$beforeLabel ${it.spoken(measure)}" },
                        )
                ).joinToString(". "),
            ),
            isFuture = bucket.from > today,
        )
    }
    val groups = if (hasYears) {
        buckets.withIndex().groupBy { it.value.from.year }.map { (year, items) ->
            ColumnGroup(
                range = StatsRange.Year(year),
                label = "$year",
                value = years[year]?.text(measure),
                firstColumn = items.first().index,
                columnCount = items.size,
            )
        }
    } else {
        emptyList()
    }
    return ColumnChart(columns, scale, groups, kinds, beforeLabel)
}

private fun List<StatsBucket>.hasYears(unit: StatsUnit?): Boolean =
    unit == StatsUnit.QUARTER || (unit == StatsUnit.MONTH && size > MONTHS_WITH_NAMES)

private fun StatsBucket.label(unit: StatsUnit?): String =
    when (unit) {
        StatsUnit.DAY -> {
            from.toText(hasWeekday = true)
        }

        StatsUnit.MONTH -> {
            "${MONTH_NAMES[from.month.number - 1]} ${from.year}"
        }

        StatsUnit.QUARTER -> {
            val first = (from.month.number - 1) / 3 * 3 + 1
            "${shortMonth(first)} – ${shortMonth(first + 2)} ${from.year}"
        }

        StatsUnit.WEEK, null -> {
            datesText(from, to)
        }
    }

/** The first and last month of all time are shown as whole ones, although the history begins or ends in them. */
private fun StatsBucket.range(
    unit: StatsUnit?,
    around: StatsRange,
): StatsRange {
    if (around != StatsRange.AllTime) return StatsRange.of(from, to)
    return when (unit) {
        StatsUnit.MONTH -> StatsRange.Month(from.year, from.month.number)
        else -> StatsRange.of(from, to)
    }
}

private fun StatsBucket.axisLabel(
    unit: StatsUnit?,
    index: Int,
    count: Int,
    isCompact: Boolean,
): String? {
    val month = shortMonth(from.month.number)
    return when (unit) {
        StatsUnit.DAY -> when {
            count <= DAYS_OF_WEEK -> weekdayName(from.weekday).take(3)
            count > DAYS_WITH_NUMBERS -> month.takeIf { from.day == 1 }
            else -> "${from.day}".takeIf { index % (if (isCompact) SPARSE_DAYS else 2) == 0 }
        }

        StatsUnit.WEEK -> month.takeIf { from.day <= DAYS_OF_WEEK }

        else -> month
    }
}

/** From the start of the one to the end of the other, whichever is first. */
fun rangeOfColumns(
    first: Column,
    last: Column,
    today: LocalDate,
): StatsRange {
    val one = first.range.days(today)
    val other = last.range.days(today)
    if (one == null || other == null) return first.range
    return StatsRange.of(minOf(one.start, other.start), maxOf(one.endInclusive, other.endInclusive))
}

fun ColumnChart.table(
    measure: StatsMeasure,
    unit: StatsUnit?,
): TableModel {
    val hasKinds = kinds.size > 1
    val hasBefore = columns.any { column -> column.tip.rows.any { it.kind == null } }
    val name = when (unit) {
        StatsUnit.DAY -> "Day"
        StatsUnit.WEEK -> "Week"
        StatsUnit.MONTH -> "Month"
        StatsUnit.QUARTER -> "Quarter"
        null -> "Time"
    }
    return TableModel(
        headers = listOf(name, if (hasKinds) "All" else measure.label) +
            (if (hasKinds) kinds.map { it.label } else emptyList()) +
            (if (hasBefore) listOf("Before") else emptyList()),
        rows = columns.filterNot { it.isFuture }.reversed().map { column ->
            fun cell(kind: StatsKind?) =
                column.tip.rows
                    .firstOrNull { it.kind == kind }
                    ?.value ?: "–"
            listOf(column.label, column.tip.value) +
                (if (hasKinds) kinds.map(::cell) else emptyList()) +
                (if (hasBefore) listOf(cell(null)) else emptyList())
        },
    )
}

/** @param level from 0 for nothing to [MAX_LEVEL]. */
data class HeatCell(
    val hours: StatsHours,
    val time: Duration,
    val level: Int,
    val tip: ChartTip,
)

const val MAX_LEVEL = 6

/** What counts as much, so that one long day doesn't make all others look empty. */
private const val MUCH = 0.95

private fun levels(values: List<Double>): (Double) -> Int {
    val used = values.filter { it > 0 }.sorted()
    val much = used.getOrNull(ceil(used.size * MUCH).toInt() - 1) ?: return { 0 }
    return { value -> if (value <= 0) 0 else (1 + floor(value / much * MAX_LEVEL).toInt()).coerceAtMost(MAX_LEVEL) }
}

private const val HOURS_OF_DAY = 24
private const val HOURS_OF_WEEK = DAYS_OF_WEEK * HOURS_OF_DAY

/**
 * A row for each weekday, from Monday on. It is always about the time.
 *
 * @param length of a cell in hours, 1 or 2.
 */
fun StatsOverview.heatCells(length: Int): List<List<HeatCell>> {
    if (hours.size < HOURS_OF_WEEK) return emptyList()
    val times = hours.chunked(length) { it.fold(Duration.ZERO, Duration::plus) }
    val level = levels(times.map { it / 1.minutes })
    return times.chunked(HOURS_OF_DAY / length).mapIndexed { weekday, row ->
        row.mapIndexed { index, time ->
            val cell = StatsHours(weekday + 1, index * length, length)
            HeatCell(
                hours = cell,
                time = time,
                level = level(time / 1.minutes),
                tip = ChartTip(
                    value = if (time > Duration.ZERO) time.toAmount() else "Nothing",
                    label = cell.label,
                    spoken = "${cell.spoken}, ${time.toSpokenAmount()}",
                ),
            )
        }
    }
}

/** With less there is nothing to say about the time of day. */
private val ENOUGH_TIME = 5.hours
private const val BUSY_HOURS = 8

/** Like "57% between 18:00 and 02:00. Most on Fridays, 20:00 to 21:00.", null with too little time. */
fun StatsOverview.hoursText(): String? {
    if (hours.size < HOURS_OF_WEEK) return null
    val all = hours.fold(Duration.ZERO, Duration::plus)
    if (all < ENOUGH_TIME) return null
    val byHour = List(HOURS_OF_DAY) { hour -> List(DAYS_OF_WEEK) { hours[it * HOURS_OF_DAY + hour] }.fold(Duration.ZERO, Duration::plus) }

    fun timeFrom(start: Int) = List(BUSY_HOURS) { byHour[(start + it) % HOURS_OF_DAY] }.fold(Duration.ZERO, Duration::plus)
    val start = (0 until HOURS_OF_DAY).maxBy(::timeFrom)
    val busiest = hours.indices.maxBy { hours[it] }
    val day = weekdayName(busiest / HOURS_OF_DAY + 1)
    val hour = busiest % HOURS_OF_DAY
    return "${(timeFrom(start) / all).toPercent()} between ${clockText(start)} and ${clockText(start + BUSY_HOURS)}. " +
        "Most on ${day}s, ${clockText(hour)} to ${clockText(hour + 1)}."
}

fun StatsOverview.hoursTable(): TableModel {
    val byWeekday = hours.take(HOURS_OF_WEEK).chunked(HOURS_OF_DAY)
    return TableModel(
        headers = listOf("Hour") + byWeekday.indices.map { weekdayName(it + 1).take(3) },
        rows = if (byWeekday.isEmpty()) {
            emptyList()
        } else {
            List(HOURS_OF_DAY) { hour -> listOf(clockText(hour)) + byWeekday.map { it[hour].toAmount() } }
        },
    )
}

data class CalendarCell(
    val date: LocalDate,
    val level: Int,
    val tip: ChartTip,
    val isFuture: Boolean = false,
)

/** Columns of seven days from Monday on. Null for days of other years. */
fun StatsOverview.calendarCells(
    year: Int,
    measure: StatsMeasure,
    today: LocalDate,
): List<CalendarCell?> = calendarCells(calendar.associate { it.date to it.amount }, year, measure, today)

internal fun calendarCells(
    amounts: Map<LocalDate, StatsAmount>,
    year: Int,
    measure: StatsMeasure,
    today: LocalDate,
): List<CalendarCell?> {
    val level = levels(amounts.values.map { it.value(measure) })
    val first = LocalDate(year, 1, 1)
    val days = generateSequence(first) { it.plus(1, DateTimeUnit.DAY) }.takeWhile { it.year == year }.map { date ->
        val amount = amounts[date] ?: StatsAmount()
        val label = date.toText(hasWeekday = true)
        CalendarCell(
            date = date,
            level = level(amount.value(measure)),
            tip = ChartTip(
                value = if (amount.plays > 0) amount.text(measure) else "Nothing",
                label = label,
                spoken = "$label, ${if (amount.plays > 0) amount.spoken(measure) else "nothing"}",
            ),
            isFuture = date > today,
        )
    }
    return List(first.weekday - 1) { null } + days
}

fun StatsReview.calendarCells(today: LocalDate): List<CalendarCell?> =
    calendarCells(calendar.associate { it.date to it.amount }, year, StatsMeasure.TIME, today)

fun List<CalendarCell?>.calendarTable(): TableModel =
    TableModel(
        headers = listOf("Day", "Amount"),
        rows = filterNotNull().filter { it.level > 0 }.reversed().map { listOf(it.tip.label, it.tip.value) },
    )

/** How high every month of the whole history is, from 0 to 1. */
fun StatsOverview.stripPoints(measure: StatsMeasure = StatsMeasure.TIME): List<Float> {
    val values = months.map { it.amount.value(measure) }
    val most = values.maxOrNull()?.takeIf { it > 0 } ?: return values.map { 0f }
    return values.map { (it / most).toFloat() }
}

/**
 * One of several values that are compared by the length of a bar.
 *
 * @param key what it stands for, null when it isn't known.
 * @param size compared to the largest one.
 * @param share of all, only where they add up.
 */
data class BarRow<out T>(
    val key: T,
    val label: String,
    val value: String,
    val size: Float,
    val share: Double = 0.0,
)

fun <T, K> List<T>.toBars(
    measure: StatsMeasure,
    key: (T) -> K,
    label: (T) -> String,
    amount: (T) -> StatsAmount,
): List<BarRow<K>> {
    val most = maxOfOrNull { amount(it).value(measure) }?.takeIf { it > 0 } ?: return emptyList()
    // Titles can be in several of them, so only the time can be added up.
    val shared = measure.ofShares
    val all = sumOf { amount(it).value(shared) }.takeIf { it > 0 } ?: 1.0
    return map {
        BarRow(
            key = key(it),
            label = label(it),
            value = amount(it).text(measure),
            size = (amount(it).value(measure) / most).toFloat(),
            share = amount(it).value(shared) / all,
        )
    }
}

fun List<BarRow<*>>.table(
    name: String,
    measure: StatsMeasure,
): TableModel = TableModel(listOf(name, measure.label), map { listOf(it.label, it.value) })

fun List<StatsGenre>.genreBars(measure: StatsMeasure): List<BarRow<String>> = toBars(measure, { it.name }, { it.name }, { it.amount })

/** For parts of a whole. Titles can't be added up, so their shares are those of the time. */
val StatsMeasure.ofShares: StatsMeasure get() = if (this == StatsMeasure.TITLES) StatsMeasure.TIME else this

/** Every known method, also those that weren't used. By [ofShares]. */
fun StatsPlayback.methodBars(measure: StatsMeasure): List<BarRow<StatsMethod>> {
    val amounts = methods.associate { it.method to it.amount }
    return StatsMethod.entries
        .map { it to (amounts[it] ?: StatsAmount()) }
        .toBars(measure.ofShares, { it.first }, { it.first.label }, { it.second })
}

fun StatsPlayback.reasonBars(measure: StatsMeasure): List<BarRow<StatsReason>> =
    reasons
        .mapNotNull { row -> row.reason?.let { it to row.amount } }
        .sortedByDescending { (_, amount) -> amount.value(measure) }
        .toBars(measure, { it.first }, { it.first.label }, { it.second })

fun StatsPlayback.deviceBars(measure: StatsMeasure): List<BarRow<String>> =
    devices
        .mapNotNull { row -> row.device?.let { it to row.amount } }
        .toBars(measure, { it.first }, { it.first }, { it.second })

/** At home first. Empty when nobody knows. By [ofShares]. */
fun StatsPlayback.networkBars(measure: StatsMeasure): List<BarRow<Boolean>> {
    val amounts = networks.associate { it.isRemote to it.amount }
    return listOf(false, true)
        .map { it to (amounts[it] ?: StatsAmount()) }
        .toBars(measure.ofShares, { it.first }, { if (it.first) StatsText.REMOTE_NETWORK else StatsText.HOME_NETWORK }, { it.second })
}

/** Whether how it was played is known for anything. */
val StatsPlayback.hasDetails: Boolean
    get() = methods.any { it.method != null && it.amount.plays > 0 } || devices.any { it.device != null && it.amount.plays > 0 }

/** The most streams at the same time. */
fun StatsPlayback.peakChart(
    isCompact: Boolean,
    today: LocalDate,
    range: StatsRange = StatsRange.AllTime,
): ColumnChart {
    val buckets = peaks.map { StatsBucket(it.from, it.to) }
    val scale = axisScale(peaks.map { it.streams.toDouble() }, StatsMeasure.PLAYS)
    val hasYears = buckets.hasYears(unit)
    val columns = peaks.mapIndexed { index, peak ->
        val bucket = buckets[index]
        val label = bucket.label(unit)
        val value = peak.streams.counted("stream")
        Column(
            range = bucket.range(unit, range),
            parts = if (peak.streams > 0) listOf(Part(null, (peak.streams / scale.top).toFloat())) else emptyList(),
            before = null,
            label = label,
            axisLabel = if (hasYears) null else bucket.axisLabel(unit, index, buckets.size, isCompact),
            tip = ChartTip(value, label, spoken = "$label, $value"),
            isFuture = peak.from > today,
        )
    }
    val groups = if (hasYears) {
        buckets.withIndex().groupBy { it.value.from.year }.map { (year, items) ->
            ColumnGroup(StatsRange.Year(year), "$year", value = null, items.first().index, items.size)
        }
    } else {
        emptyList()
    }
    return ColumnChart(columns, scale, groups)
}

fun ColumnChart.peakTable(): TableModel =
    TableModel(listOf("Time", "Most at once"), columns.filterNot { it.isFuture }.reversed().map { listOf(it.label, it.tip.value) })

fun StatsPeople.table(measure: StatsMeasure): TableModel =
    TableModel(listOf("Person", measure.label), people.map { listOf(it.user.displayName, it.amount.text(measure)) })

/** Like "20 of 23 titles played". */
val StatsLibrary.playedText: String get() = "${titlesPlayed.toNumber()} of ${titles.counted("title")} played"

/** From 0 to 1. */
val StatsLibrary.playedShare: Float get() = if (titles == 0) 0f else (titlesPlayed / titles.toFloat()).coerceIn(0f, 1f)

/** When everything of one day was played. */
data class DayTimeline(
    val rows: List<TimelineRow>,
    /** The hours below it. */
    val ticks: List<AxisTick>,
)

/** Of a [kind], or of a [user] for the server. */
data class TimelineRow(
    val kind: StatsKind?,
    val user: UserPublic?,
    val bars: List<TimelineBar>,
) {
    val label: String get() = user?.displayName ?: kind?.label.orEmpty()
}

/** @param start from 0 to 1, like [end]. */
data class TimelineBar(
    val play: StatsPlay,
    val start: Float,
    val end: Float,
    val tip: ChartTip,
)

private const val EVENING = 16
private const val MAX_TICKS = 8
private const val MAX_TICKS_COMPACT = 5

/** @param byUser for the statistics of everyone. Null when nobody knows the time of anything. */
fun List<StatsPlay>.timeline(
    date: LocalDate,
    byUser: Boolean,
    isCompact: Boolean,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): DayTimeline? {
    val plays = filterNot { it.isImported }.sortedBy { it.startedAt }
    if (plays.isEmpty()) return null
    val midnight = date.atStartOfDayIn(zone)

    fun hourOf(time: Instant): Double = ((time - midnight) / 1.hours).coerceAtLeast(0.0)
    val first = minOf(EVENING, floor(plays.minOf { hourOf(it.startedAt) }).toInt())
    val last = maxOf(HOURS_OF_DAY, ceil(plays.maxOf { hourOf(it.endedAt) }).toInt())
    val length = (last - first).toDouble()

    fun place(time: Instant): Float = ((hourOf(time) - first) / length).toFloat().coerceIn(0f, 1f)
    val rows = plays
        .groupBy { if (byUser) it.user?.id to null else null to it.kind }
        .map { (key, group) ->
            TimelineRow(
                kind = key.second,
                user = group.first().user.takeIf { byUser },
                bars = group.map { play ->
                    val time = "${play.startedAt.toClock(zone)} – ${play.endedAt.toClock(zone)}"
                    TimelineBar(
                        play = play,
                        start = place(play.startedAt),
                        end = place(play.endedAt),
                        tip = ChartTip(
                            value = play.heading,
                            label = "$time · ${play.played.toAmount()}",
                            spoken = "${play.heading}, ${play.startedAt.toClock(zone)} to ${play.endedAt.toClock(zone)}, " +
                                play.played.toSpokenAmount(),
                        ),
                    )
                },
            )
        }.sortedBy { it.kind?.ordinal ?: 0 }
    val step = listOf(1, 2, 3, 4, 6, 12).first { length / it <= if (isCompact) MAX_TICKS_COMPACT else MAX_TICKS }
    val ticks = (first..last).filter { it % step == 0 }.map { AxisTick(((it - first) / length).toFloat(), clockText(it)) }
    return DayTimeline(rows, ticks)
}

fun List<StatsPlay>.table(
    isServer: Boolean,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): TableModel =
    TableModel(
        headers = listOfNotNull("Title", "Person".takeIf { isServer }, "Start", "Time", "Device"),
        rows = map { play ->
            listOfNotNull(
                listOfNotNull(play.heading, play.episodeText).joinToString(" "),
                play.user
                    ?.displayName
                    .orEmpty()
                    .takeIf { isServer },
                play.timeText(zone),
                play.played.toAmount(),
                play.device ?: "–",
            )
        },
    )

/** One day of the history with everything that was played on it. */
data class HistoryDay(
    val date: LocalDate,
    val label: String,
    /** Like "3 hr 20 min", also with what isn't loaded yet. */
    val total: String,
    val plays: List<StatsPlay>,
)

fun StatsHistory.byDay(
    today: LocalDate,
    zone: TimeZone = TimeZoneContext.System.currentTimeZone(),
): List<HistoryDay> {
    val totals = days.associate { it.date to it.amount.time }
    return plays.groupBy { it.startedAt.toLocalDateTime(zone).date }.map { (date, plays) ->
        val time = totals[date] ?: plays.fold(Duration.ZERO) { sum, play -> sum + play.played }
        HistoryDay(date, date.toDayText(today), time.toAmount(), plays)
    }
}
