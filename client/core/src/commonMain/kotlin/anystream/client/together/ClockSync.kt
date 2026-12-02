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
package anystream.client.together

import kotlin.concurrent.Volatile

private const val MAX_SAMPLES = 8

/**
 * Knows the time of the server. An answer that took long says little about it, because nobody knows
 * which direction was slow, so the fastest of the last answers counts. All times are in milliseconds.
 */
internal class ClockSync {
    private class Sample(
        val roundTrip: Long,
        val offset: Long,
    )

    private val samples = ArrayDeque<Sample>()

    /** What has to be added to the time of this device, null until it is known. */
    @Volatile
    var offset: Long? = null
        private set

    fun add(
        sentAt: Long,
        receivedAt: Long,
        serverTime: Long,
    ) {
        val roundTrip = receivedAt - sentAt
        if (roundTrip < 0) return
        if (samples.size == MAX_SAMPLES) samples.removeFirst()
        samples.addLast(Sample(roundTrip, serverTime + roundTrip / 2 - receivedAt))
        offset = samples.minBy { it.roundTrip }.offset
    }
}
