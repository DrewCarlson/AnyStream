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

import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Segments to prepare ahead of the last requested one, before pausing. */
internal const val SEGMENTS_AHEAD = 20

/** For seeking back a little. */
private const val SEGMENTS_BEHIND = 10

internal const val MAX_SESSION_SIZE = 1_000_000_000L

/** A file is opened a moment after its path was returned. */
private val REQUEST_PROTECTION = 30.seconds

/** Decides which finished segments of a session are kept. */
internal class SegmentStore(
    private val maxSize: Long = MAX_SESSION_SIZE,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private val sizes = sortedMapOf<Int, Long>()
    private val requests = mutableMapOf<Int, TimeMark>()

    /** The segment that was requested last. */
    @get:Synchronized
    var position = 0
        private set

    @Synchronized
    fun add(
        segment: Int,
        size: Long,
    ) {
        sizes[segment] = size
    }

    @Synchronized
    fun request(segment: Int) {
        position = segment
        requests[segment] = timeSource.markNow()
    }

    /**
     * Forget segments that aren't needed soon and return them, their files have to be deleted.
     *
     * @param run the segments of the current conversion, which would have to start again for those after [position].
     * @param isSpaceLow to keep only what is needed.
     */
    @Synchronized
    fun evict(
        run: IntRange,
        isSpaceLow: Boolean = false,
    ): List<Int> {
        var excess = sizes.values.sum() - if (isSpaceLow) 0 else maxSize
        if (excess <= 0) return emptyList()
        requests.values.removeAll { it.elapsedNow() > REQUEST_PROTECTION }
        val behind = sizes.keys.filter { it < position - SEGMENTS_BEHIND }
        val ahead = sizes.keys.filter { it > position + SEGMENTS_AHEAD && it !in run }.asReversed()
        return (behind + ahead)
            .filter { it !in requests }
            .takeWhile { segment ->
                val isNeeded = excess > 0
                excess -= sizes.getValue(segment)
                isNeeded
            }.onEach(sizes::remove)
    }
}
