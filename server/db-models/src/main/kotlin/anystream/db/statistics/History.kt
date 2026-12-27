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
package anystream.db.statistics

import anystream.models.MetadataId
import anystream.models.UserId
import anystream.models.api.StatsHours
import anystream.models.api.StatsQuery
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

/**
 * The entries that fit to all filters, with their positions in the columns of [Plays]. A period isn't one of the filters,
 * as most views also need what was before.
 */
internal class Selection(
    val plays: Plays,
    private val rows: IntArray,
    val size: Int,
    /** What counts of each entry, which is less than all of it with a limit to some hours. */
    private val millis: IntArray,
    /** The days on which they started, of all entries. */
    private val days: IntArray,
) {
    inline fun forEach(action: (row: Int, day: Int, millis: Int) -> Unit) {
        for (index in 0..<size) {
            val row = rowAt(index)
            action(row, dayOf(row), millisAt(index))
        }
    }

    inline fun forEachIn(
        period: Period,
        action: (row: Int, day: Int, millis: Int) -> Unit,
    ) = forEach { row, day, millis -> if (day in period) action(row, day, millis) }

    fun rowAt(index: Int): Int = rows[index]

    fun dayOf(row: Int): Int = days[row]

    fun millisAt(index: Int): Int = millis[index]
}

/** The history as it looks in one time zone. */
internal class History(
    val plays: Plays,
    zone: TimeZone,
    now: Instant,
    /** Which of the [Plays.items] can be seen, null for all. */
    private val isVisible: BooleanArray?,
) {
    val clock = LocalClock(
        zone = zone,
        from = minOf(plays.start.firstOrNull() ?: Long.MAX_VALUE, now.toEpochMilliseconds()),
        to = maxOf(plays.start.lastOrNull() ?: 0, now.toEpochMilliseconds()) + DAY,
    )
    val now: Long = now.toEpochMilliseconds()
    val today: Int = clock.dayOf(this.now)
    private val days = IntArray(plays.size) { clock.dayOf(plays.start[it]) }

    /** Imported entries that can't all have been played on their day, because whole seasons were marked as watched at once. */
    private val isUndated: BooleanArray? = findUndated()

    /** Null when there is no history at all. */
    val firstDay: Int? = (0..<plays.size).firstOrNull(::canSee)?.let(days::get)
    val lastDay: Int? = (plays.size - 1 downTo 0).firstOrNull(::canSee)?.let(days::get)

    /** Since when devices and playback are recorded, null when they never were. */
    val detailsSince: Int? = (0..<plays.size)
        .firstOrNull { canSee(it) && (plays.device[it] != UNKNOWN || plays.method[it].toInt() != UNKNOWN) }
        ?.let(days::get)

    /** The first day of one user, or of all when [userId] is null. */
    fun firstDayOf(
        userId: UserId?,
        withImported: Boolean,
    ): Int? {
        val user = userId?.let(plays.users::indexOf)
        return (0..<plays.size)
            .firstOrNull { row ->
                canSee(row) && (user == null || plays.user[row] == user) && (withImported || !plays.isFrom(row, PlaySource.IMPORTED))
            }?.let(days::get)
    }

    private fun canSee(row: Int): Boolean = isVisible == null || isVisible[plays.item[row]]

    /** Whether nobody knows the day and hour. */
    fun isUndated(row: Int): Boolean = isUndated?.get(row) == true

    fun dayOf(row: Int): Int = days[row]

    private fun findUndated(): BooleanArray? {
        val imported = (0..<plays.size).filter { plays.isFrom(it, PlaySource.IMPORTED) }
        if (imported.isEmpty()) return null
        val result = BooleanArray(plays.size)
        imported.groupBy { plays.user[it] to days[it] }.values.forEach { rows ->
            if (rows.sumOf { plays.played[it].toLong() } > DAY) rows.forEach { result[it] = true }
        }
        return result
    }

    /** The whole history or a part of it, null without a history. */
    fun periodOf(
        from: LocalDate?,
        to: LocalDate?,
    ): Period? {
        val first = firstDay ?: return null
        val start = from?.epochDay ?: minOf(first, to?.epochDay ?: first)
        return Period(start, to?.epochDay ?: maxOf(today, lastDay ?: today, start))
    }

    /** @param titleId for the entries of a single title. */
    fun select(
        query: StatsQuery,
        titleId: MetadataId? = null,
    ): Selection {
        val rows = IntArray(plays.size)
        val millis = IntArray(plays.size)
        val filter = Filter(query, titleId)
        var size = 0
        for (row in 0..<plays.size) {
            if (!canSee(row) || !filter.accepts(row)) continue
            val part = if (query.hours == null) plays.played[row] else timeIn(row, filter.hours)
            if (query.hours != null && part == 0) continue
            rows[size] = row
            millis[size] = part
            size++
        }
        return Selection(plays, rows, size, millis, days)
    }

    private inner class Filter(
        query: StatsQuery,
        titleId: MetadataId?,
    ) {
        private val isKnown: Boolean
        private val user = query.userId?.let(plays.users::indexOf)
        private val kind = query.kind
        private val library = query.libraryId?.let(plays.libraries::indexOf)
        private val device = query.device?.let(plays.devices::indexOf)
        private val genre = query.genre?.let(plays.genres::indexOf)
        private val title = titleId?.let { id -> plays.titles.indexOfFirst { it.id == id } }
        private val method = query.method?.ordinal
        private val reason = query.reason?.bit
        private val remote = query.isRemote?.let { if (it) 1 else 0 }
        val hours = query.hours?.toCells() ?: BooleanArray(WEEK_HOURS)

        init {
            isKnown = listOf(user, library, device, genre, title).none { it == UNKNOWN }
        }

        fun accepts(row: Int): Boolean {
            if (!isKnown) return false
            if (user != null && plays.user[row] != user) return false
            if (library != null && plays.library[row] != library) return false
            if (device != null && plays.device[row] != device) return false
            if (method != null && plays.method[row].toInt() != method) return false
            if (reason != null && plays.reasons[row].toInt() and reason == 0) return false
            if (remote != null && plays.remote[row].toInt() != remote) return false
            if (kind == null && genre == null && title == null) return true
            val number = plays.titleOf(row)
            val played = plays.titles[number]
            return (title == null || number == title) && (kind == null || played.kind == kind) && (genre == null || genre in played.genres)
        }
    }

    private fun timeIn(
        row: Int,
        hours: BooleanArray,
    ): Int {
        var sum = 0L
        forEachHour(row) { hour, millis -> if (hours[hour]) sum += millis }
        return sum.toInt()
    }

    /** The time of an entry in each hour, as if its pauses were spread over it because nobody knows when they were. */
    inline fun forEachHour(
        row: Int,
        action: (hour: Int, millis: Long) -> Unit,
    ) {
        if (isUndated(row)) return
        val start = plays.start[row]
        val span = plays.span[row].toLong()
        val played = plays.played[row].toLong()
        clock.forEachHour(start, start + span) { hour, from, to ->
            // Rounded so that the parts add up.
            action(hour, played * (to - start) / span - played * (from - start) / span)
        }
    }
}

/** Which hours of a week are meant. */
internal fun StatsHours.toCells(): BooleanArray {
    val first = (weekday - 1) * 24 + hour
    return BooleanArray(WEEK_HOURS) { it in first..<first + length }
}
