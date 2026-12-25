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

import org.w3c.dom.HTMLMediaElement
import kotlin.js.json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

class StartPositionTest {
    private fun element(
        readyState: Int = 0,
        currentTime: Double = 0.0,
    ) = json("readyState" to readyState, "currentTime" to currentTime).unsafeCast<HTMLMediaElement>()

    @Test
    fun startsLaterOnlyBeforeAnythingHasLoaded() {
        assertEquals(90.0, element().apply { loadFrom(90.seconds) }.currentTime)
        assertEquals(0.0, element().apply { loadFrom(ZERO) }.currentTime)
        assertEquals(5.0, element(readyState = 1, currentTime = 5.0).apply { loadFrom(90.seconds) }.currentTime)
    }

    @Test
    fun movesOnlyWhenItIsSomewhereElse() {
        assertEquals(90.0, element(readyState = 1).apply { moveTo(90.seconds) }.currentTime)
        assertEquals(89.7, element(readyState = 1, currentTime = 89.7).apply { moveTo(90.seconds) }.currentTime)
        assertEquals(0.0, element(readyState = 1, currentTime = 90.0).apply { moveTo(ZERO) }.currentTime)
    }
}
