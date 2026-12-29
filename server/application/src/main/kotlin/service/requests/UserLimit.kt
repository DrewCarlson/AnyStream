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
package anystream.service.requests

import anystream.models.UserId
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Lets each user do something [count] times in the [interval]. */
internal class UserLimit(
    private val count: Int,
    private val interval: Duration,
    private val clock: Clock,
) {
    private val timesByUser = HashMap<UserId?, List<Instant>>()

    /** Counts it, unless the user has done it too often. */
    @Synchronized
    fun take(userId: UserId?): Boolean {
        val now = clock.now()
        timesByUser.replaceAll { _, times -> times.filter { now - it in Duration.ZERO..<interval } }
        timesByUser.values.removeIf { it.isEmpty() }
        val times = timesByUser[userId].orEmpty()
        if (times.size >= count) return false
        timesByUser[userId] = times + now
        return true
    }
}
