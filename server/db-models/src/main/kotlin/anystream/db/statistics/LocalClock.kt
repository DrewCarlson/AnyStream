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

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaZoneId
import java.time.Instant
import java.time.zone.ZoneRules

internal const val HOUR = 3_600_000L
internal const val DAY = 24 * HOUR

/** All cells of a week, from Monday 0:00 on. */
internal const val WEEK_HOURS = 7 * 24

/** 1 January 1970 was a Thursday. */
private const val FIRST_WEEKDAY = 3

internal val LocalDate.epochDay: Int get() = toEpochDays().toInt()

internal fun dateOf(day: Int): LocalDate = LocalDate.fromEpochDays(day)

/** From 0 for Monday. */
internal fun weekdayOf(day: Int): Int = Math.floorMod(day + FIRST_WEEKDAY, 7)

/** What clocks in [zone] show between two moments, in milliseconds since 1970 like all times here. */
internal class LocalClock(
    zone: TimeZone,
    from: Long,
    to: Long,
) {
    private val rules: ZoneRules = zone.toJavaZoneId().rules

    /** When clocks changed, and by how much they differ from UTC since then. */
    val changes: LongArray
    val offsets: IntArray

    init {
        val times = mutableListOf(Long.MIN_VALUE)
        val offsets = mutableListOf(offset(Instant.ofEpochMilli(from)))
        var next = rules.nextTransition(Instant.ofEpochMilli(from))
        while (next != null && next.instant.toEpochMilli() <= to) {
            times += next.instant.toEpochMilli()
            offsets += offset(next.instant)
            next = rules.nextTransition(next.instant)
        }
        changes = times.toLongArray()
        this.offsets = offsets.toIntArray()
    }

    private fun offset(time: Instant): Int = rules.getOffset(time).totalSeconds * 1000

    private var last = 0

    fun indexAt(time: Long): Int {
        // Nearly all requests are sorted.
        while (last > 0 && time < changes[last]) last--
        while (last < changes.size - 1 && time >= changes[last + 1]) last++
        return last
    }

    /** The time that clocks show, as if it was UTC. */
    fun localTime(time: Long): Long = time + offsets[indexAt(time)]

    fun dayOf(time: Long): Int = Math.floorDiv(localTime(time), DAY).toInt()

    /** The first moment of a [day]. */
    fun startOf(day: Int): Long {
        val midnight = day * DAY
        // Clocks can skip midnight or show it twice.
        val index = changes.indices.firstOrNull { index ->
            val end = if (index < changes.size - 1) changes[index + 1] else Long.MAX_VALUE
            midnight - offsets[index] < end
        } ?: (changes.size - 1)
        return maxOf(midnight - offsets[index], changes[index])
    }

    /**
     * Splits the time from [start] to [end] at each full hour that clocks show, and when they change.
     *
     * @param action gets the hour of the week and the part of the time.
     */
    inline fun forEachHour(
        start: Long,
        end: Long,
        action: (hour: Int, from: Long, to: Long) -> Unit,
    ) {
        var time = start
        while (time < end) {
            val index = indexAt(time)
            val local = time + offsets[index]
            val nextHour = time + HOUR - Math.floorMod(local, HOUR)
            val nextChange = if (index < changes.size - 1) changes[index + 1] else Long.MAX_VALUE
            val until = minOf(nextHour, nextChange, end)
            val weekday = weekdayOf(Math.floorDiv(local, DAY).toInt())
            action(weekday * 24 + (Math.floorMod(local, DAY) / HOUR).toInt(), time, until)
            time = until
        }
    }
}
