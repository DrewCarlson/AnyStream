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
package anystream.util

import kotlin.js.Date
import kotlin.test.Test
import kotlin.test.assertEquals

class TimeFormatTest {
    // Half a minute away from the next unit, so that a slow test doesn't matter.
    private fun fromNow(minutes: Int) = Date.now().toLong() + minutes * 60_000L

    @Test
    fun tellsHowLongAgoSomethingWas() {
        assertEquals("just now", relativeTimeAgo(fromNow(0)))
        assertEquals("1 minute ago", relativeTimeAgo(fromNow(-1) - 30_000))
        assertEquals("5 minutes ago", relativeTimeAgo(fromNow(-5) - 30_000))
        assertEquals("1 hour ago", relativeTimeAgo(fromNow(-61)))
        assertEquals("2 days ago", relativeTimeAgo(fromNow(-2 * 24 * 60 - 1)))
    }

    @Test
    fun tellsWhenSomethingHappens() {
        assertEquals("in a moment", relativeTimeUntil(fromNow(-1)))
        assertEquals("in 2 minutes", relativeTimeUntil(fromNow(2) + 30_000))
        assertEquals("in 1 hour", relativeTimeUntil(fromNow(61)))
    }

    @Test
    fun tellsHowLongSomethingTook() {
        assertEquals(
            listOf("12s", "3m", "3m 47s", "1h", "2h 5m"),
            listOf(12L, 180L, 227L, 3_600L, 7_503L).map(::friendlyDuration),
        )
    }
}
