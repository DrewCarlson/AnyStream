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
package anystream.service.stream

import anystream.models.api.SessionGraph
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource

private val INTERVAL = 5.seconds

/** Ten minutes. */
private const val INTERVALS = 120

/** Players load several segments at once and then nothing for a while. */
private const val AVERAGED_INTERVALS = 6
private const val CONVERTED_INTERVALS = 3

/** Less can't be compared with what was converted meanwhile. */
private const val MIN_RUNNING_MS = 500

/** The bandwidth changes all the time, and each change is sent to all administrators who look at it. */
private const val BANDWIDTH_STEP = 100_000.0

/** What a stream needed in the last minutes, only kept in memory. */
class SessionActivity internal constructor(
    timeSource: TimeSource = TimeSource.Monotonic,
) {
    /** In rings, with one more for the time that isn't over. */
    private val sentBytes = LongArray(INTERVALS + 1)
    private val convertedMs = LongArray(INTERVALS + 1)
    private val runningMs = LongArray(INTERVALS + 1)
    private val start = timeSource.markNow()
    private var current = 0L

    private fun advance() {
        val now = (start.elapsedNow() / INTERVAL).toLong()
        val first = maxOf(current + 1, now - INTERVALS)
        for (interval in first..now) {
            listOf(sentBytes, convertedMs, runningMs).forEach { it[interval.position] = 0 }
        }
        current = maxOf(current, now)
    }

    private val Long.position: Int get() = (this % (INTERVALS + 1)).toInt()

    @Synchronized
    fun addSent(bytes: Long) {
        advance()
        sentBytes[current.position] += bytes
    }

    /** @param media how much of the video is ready now. */
    @Synchronized
    internal fun addConverted(media: Duration) {
        advance()
        convertedMs[current.position] += media.inWholeMilliseconds
    }

    /** Conversions pause when they are far enough ahead, which says nothing about their speed. */
    @Synchronized
    internal fun addRunning(time: Duration) {
        advance()
        runningMs[current.position] += time.inWholeMilliseconds
    }

    /** In bits per second, null in the first seconds. */
    @Synchronized
    fun averageBandwidth(): Long? {
        advance()
        val age = start.elapsedNow()
        if (age < INTERVAL) return null
        val first = maxOf(0, current - AVERAGED_INTERVALS)
        val bytes = (first..current).sumOf { sentBytes[it.position] }
        val seconds = (age - INTERVAL * first.toInt()).toDouble(DurationUnit.SECONDS)
        return (bytes * 8 / seconds / BANDWIDTH_STEP).roundToLong() * BANDWIDTH_STEP.toLong()
    }

    @Synchronized
    fun toGraph(): SessionGraph {
        advance()
        val intervals = maxOf(0, current - INTERVALS)..<current
        return SessionGraph(
            interval = INTERVAL,
            bandwidth = intervals.map { sentBytes[it.position] * 8 / INTERVAL.inWholeSeconds },
            speed = intervals.map { interval ->
                // Whole segments become ready at once.
                val range = maxOf(intervals.first, interval - CONVERTED_INTERVALS + 1)..interval
                val running = range.sumOf { runningMs[it.position] }
                val isRunning = runningMs[interval.position] >= MIN_RUNNING_MS
                if (isRunning) range.sumOf { convertedMs[it.position] }.toFloat() / running else null
            },
        )
    }
}
