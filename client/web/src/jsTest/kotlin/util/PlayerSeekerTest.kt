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

import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.promise
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

@OptIn(DelicateCoroutinesApi::class)
class PlayerSeekerTest {
    private val seeks = mutableListOf<Duration>()
    private var position = 5.minutes
    private var duration = 10.minutes
    private val seeker = PlayerSeeker(GlobalScope, { position }, { duration }) { seeks += it }

    @Test
    fun addsUpRepeatedSeeks() =
        GlobalScope.promise {
            repeat(5) { seeker.seekBy(10.seconds) }
            seeker.seekBy((-30).seconds)
            assertEquals(5.minutes + 20.seconds, seeker.target)
            assertEquals(emptyList(), seeks)
            delay(300.milliseconds)
            assertEquals(listOf(5.minutes + 20.seconds), seeks)
            assertEquals(null, seeker.target)
        }

    @Test
    fun staysInsideOfTheVideo() {
        seeker.seekBy(-1.minutes * 20)
        seeker.commit()
        seeker.seekBy(1.minutes * 20)
        seeker.commit()
        assertEquals(listOf(ZERO, 10.minutes), seeks)
    }

    @Test
    fun draggingOnlySeeksWhenItEnds() =
        GlobalScope.promise {
            seeker.seekBy(10.seconds)
            assertFalse(seeker.isMoving)
            seeker.move(1.minutes)
            delay(300.milliseconds)
            assertTrue(seeker.isMoving)
            assertEquals(1.minutes, seeker.target)
            assertEquals(emptyList(), seeks)
            seeker.commit()
            assertEquals(listOf(1.minutes), seeks)
            assertFalse(seeker.isMoving)

            seeker.move(2.minutes)
            seeker.cancel()
            seeker.commit()
            assertEquals(listOf(1.minutes), seeks)
        }

    @Test
    fun doesNothingWithoutADuration() {
        duration = ZERO
        seeker.seekBy(10.seconds)
        seeker.commit()
        assertEquals(null, seeker.target)
        assertEquals(emptyList(), seeks)
        seeker.move(1.minutes)
        assertFalse(seeker.isMoving)
    }

    @Test
    fun findsTheShareOfABar() {
        assertEquals(0.5, shareOf(150.0, left = 100.0, width = 100.0))
        assertEquals(0.0, shareOf(20.0, left = 100.0, width = 100.0))
        assertEquals(1.0, shareOf(900.0, left = 100.0, width = 100.0))
        assertEquals(0.0, shareOf(20.0, left = 0.0, width = 0.0))
    }
}
