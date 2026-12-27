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

import anystream.models.api.StatsAmount
import kotlin.time.Duration.Companion.milliseconds

/** Numbers without the objects that a HashSet would need for each of them. Not negative. */
internal class LongSet(
    capacity: Int = 64,
) {
    private var values = LongArray(Integer.highestOneBit(maxOf(capacity, 8)) * 2) { -1 }
    var size = 0
        private set

    /** Returns false when it is in it already. */
    fun add(value: Long): Boolean {
        if (size * 2 >= values.size) grow()
        if (!insert(value)) return false
        size++
        return true
    }

    private fun insert(value: Long): Boolean {
        val mask = values.size - 1
        var index = mix(value) and mask
        while (values[index] >= 0) {
            if (values[index] == value) return false
            index = (index + 1) and mask
        }
        values[index] = value
        return true
    }

    private fun grow() {
        val previous = values
        values = LongArray(previous.size * 2) { -1 }
        previous.forEach { if (it >= 0) insert(it) }
    }

    private fun mix(value: Long): Int {
        val mixed = value * -0x61c8864680b583ebL
        return (mixed xor (mixed ushr 32)).toInt()
    }
}

/** Adds up entries in several groups at once. */
internal class Tally(
    val groups: Int,
) {
    private val time = LongArray(groups)
    private val plays = IntArray(groups)
    private val titles = IntArray(groups)
    private val counted = LongSet()

    /** @param title its number, which counts once in each group. */
    fun add(
        group: Int,
        title: Int,
        millis: Int,
    ) {
        time[group] += millis.toLong()
        plays[group]++
        if (counted.add((group.toLong() shl Int.SIZE_BITS) or title.toLong())) titles[group]++
    }

    fun isEmpty(group: Int): Boolean = plays[group] == 0

    fun timeOf(group: Int): Long = time[group]

    fun playsOf(group: Int): Int = plays[group]

    operator fun get(group: Int) = StatsAmount(time[group].milliseconds, plays[group], titles[group])
}
