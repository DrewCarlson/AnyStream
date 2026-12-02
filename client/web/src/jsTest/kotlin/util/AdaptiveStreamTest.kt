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

import js.objects.unsafeJso
import kotlin.test.Test
import kotlin.test.assertEquals

class AdaptiveStreamTest {
    /** The time that the bandwidth is measured from. */
    private fun startAfter(
        waited: Double,
        state: Int = 2,
    ): Double {
        val request = unsafeJso<dynamic> {
            readyState = state
            requestTime = 10_000.0
        }
        ignoreConversionTime(request, now = 10_000.0 + waited)
        return request.requestTime.unsafeCast<Double>()
    }

    @Test
    fun onlyCountsTheDownloadWhileTheEncoderStarts() {
        assertEquals(11_999.0, startAfter(2_000.0))
        assertEquals(10_000.0, startAfter(2_000.0, state = 3))
        // Something was received in the same millisecond.
        assertEquals(10_000.0, startAfter(0.0))
    }

    @Test
    fun countsTheTimeOfSlowConversions() = assertEquals(10_000.0, startAfter(5_000.0))
}
