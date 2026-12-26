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
package anystream.activity

import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class WorkHistoryTest :
    FunSpec({
        val start = Instant.fromEpochSeconds(1_800_000_000)
        val active = setOf(ActivityKind.PREVIEWS)

        fun totals(
            done: Int,
            failed: Int = 0,
        ) = listOf(WorkTotals(ActivityKind.PREVIEWS, done, failed))

        test("an empty queue is one entry with everything since it had something to do") {
            val batches = WorkBatches()
            batches.update(active, totals(0), start).shouldBeEmpty()
            batches.update(active, totals(7), start + 1.minutes).shouldBeEmpty()
            batches.update(emptySet(), totals(8, failed = 1), start + 2.minutes).shouldBeEmpty()
            batches.isOpen shouldBe true
            batches.update(emptySet(), totals(8, failed = 1), start + 3.minutes).single().run {
                kind shouldBe ActivityKind.PREVIEWS
                result shouldBe ActivityResult.DONE
                done to failed shouldBe (8 to 1)
                startedAt shouldBe start
                finishedAt shouldBe start + 2.minutes
            }
            batches.isOpen shouldBe false

            batches.update(active, totals(8, failed = 1), start + 1.hours)
            batches.update(emptySet(), totals(8, failed = 2), start + 1.hours)
            batches.update(emptySet(), totals(8, failed = 2), start + 1.hours + BATCH_ENDS_AFTER).single().run {
                result shouldBe ActivityResult.FAILED
                done to failed shouldBe (0 to 1)
            }
        }

        test("a queue that did nothing isn't an entry, and a short pause doesn't end it") {
            val batches = WorkBatches()
            batches.update(active, totals(0), start)
            batches.update(emptySet(), totals(0), start + 1.seconds)
            batches.update(active, totals(0), start + 3.seconds)
            batches.update(emptySet(), totals(0), start + 7.seconds).shouldBeEmpty()
            batches.update(emptySet(), totals(0), start + 1.minutes).shouldBeEmpty()
            batches.isOpen shouldBe false
        }

        test("work that takes longer than a day is an entry each day") {
            val batches = WorkBatches()
            batches.update(active, totals(0), start)
            batches.update(active, totals(100), start + 24.hours).single().done shouldBe 100
            batches.update(active, totals(150), start + 25.hours).shouldBeEmpty()
            batches.update(active, totals(180), start + 49.hours).single().done shouldBe 80
        }
    })
