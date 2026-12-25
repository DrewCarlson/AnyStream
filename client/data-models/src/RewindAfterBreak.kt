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
package anystream.models

import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * Where to continue what was stopped at [position], a little earlier after a break to get back into it.
 * The server starts to convert at the same place.
 *
 * @param updatedAt when it was stopped.
 */
fun rewindAfterBreak(
    position: Duration,
    updatedAt: Instant,
    now: Instant,
): Duration {
    val pause = now - updatedAt
    val rewind = when {
        pause < 10.minutes -> ZERO
        pause < 1.days -> 5.seconds
        else -> 10.seconds
    }
    return (position - rewind).coerceAtLeast(ZERO)
}
