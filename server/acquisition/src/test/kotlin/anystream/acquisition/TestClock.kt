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
package anystream.acquisition

import anystream.db.ACQUISITION_TIME
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Instant

/** Only goes on when a test says so. */
class TestClock(
    private var time: Instant = ACQUISITION_TIME,
) : Clock {
    override fun now(): Instant = time

    fun advance(duration: Duration) {
        time += duration
    }
}
