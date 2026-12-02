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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class SegmentStoreTest :
    FunSpec({
        val time = TestTimeSource()

        /** Every segment has a size of 1. */
        fun storeOf(
            segments: IntRange,
            position: Int,
            maxSize: Long,
        ) = SegmentStore(maxSize, time).apply {
            segments.forEach { add(it, 1) }
            request(position)
        }

        test("nothing is removed while a session is small") {
            storeOf(0..99, position = 50, maxSize = 100).evict(0..99).shouldBeEmpty()
        }

        test("the oldest are removed first, and only as many as necessary") {
            val store = storeOf(0..99, position = 50, maxSize = 95)
            store.evict(0..99) shouldBe (0..4).toList()
            store.evict(0..99).shouldBeEmpty()
        }

        test("what is around the player stays, also when that is too much") {
            storeOf(0..99, position = 50, maxSize = 1).evict(0..99) shouldBe (0..39).toList()
        }

        test("those furthest away from the player follow, but not from the current conversion") {
            val store = storeOf(0..99, position = 10, maxSize = 90)
            store.evict(run = 0..4) shouldBe (99 downTo 90).toList()
            storeOf(0..99, position = 10, maxSize = 1).evict(run = 11..94) shouldBe (99 downTo 95).toList()
        }

        test("what was requested recently stays") {
            val store = storeOf(0..99, position = 3, maxSize = 1)
            time += 20.seconds
            store.request(50)
            store.evict(0..99) shouldBe (0..39).toList() - 3
            time += 11.seconds
            store.evict(0..99) shouldBe listOf(3)
        }

        test("only what is needed stays when there is little space") {
            val store = storeOf(0..99, position = 50, maxSize = 1000)
            store.evict(45..60, isSpaceLow = true) shouldBe (0..39).toList() + (99 downTo 71)
        }

        test("a segment that was converted again counts once") {
            val store = storeOf(0..9, position = 9, maxSize = 10)
            repeat(5) { store.add(3, 1) }
            store.evict(0..9).shouldBeEmpty()
        }

        test("the space is shared with the other sizes of a stream") {
            storeOf(0..99, position = 50, maxSize = 120).evict(0..99, otherSize = 25) shouldBe (0..4).toList()
        }

        test("a size that was left only keeps what was requested just now") {
            val store = storeOf(0..9, position = 5, maxSize = 100)
            store.evictLeft(0).shouldBeEmpty()
            store.evictLeft(2) shouldBe listOf(0, 1)
            store.evictLeft(Long.MAX_VALUE) shouldBe listOf(2, 3, 4, 6, 7, 8, 9)
            store.size shouldBe 1
        }
    })
