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
package anystream.acquisition.decision

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

class SeedingGoalTest :
    FunSpec({
        fun find(
            provider: SeedingTarget? = null,
            packs: SeedingTarget? = null,
            client: SeedingTarget? = null,
            minimum: SeedingMinimum = SeedingMinimum(),
            isPack: Boolean = false,
            isPrivate: Boolean? = false,
        ): SeedingGoal? = findSeedingGoal(provider, packs, client, minimum, isPack, isPrivate)

        test("one of ratio and time is enough, unless both are needed") {
            val either = SeedingGoal(SeedingTarget(ratio = 2.0, time = 3.days))
            either.isReached(2.0, 0.days) shouldBe true
            either.isReached(0.5, 3.days) shouldBe true
            either.isReached(1.9, 2.days) shouldBe false
            either.isReached(null, null) shouldBe false
            val both = SeedingGoal(SeedingTarget(ratio = 2.0, time = 3.days, needsBoth = true))
            both.isReached(2.0, 2.days) shouldBe false
            both.isReached(2.0, 3.days) shouldBe true
            SeedingGoal(SeedingTarget(ratio = 2.0, needsBoth = true)).isReached(2.0, null) shouldBe true
        }

        test("what the site asks for has to be met as well") {
            val target = SeedingTarget(ratio = 1.0)
            val byTime = SeedingGoal(target, SeedingMinimum(ratio = 5.0, time = 72.hours))
            byTime.isReached(1.0, 71.hours) shouldBe false
            // The ratio doesn't count when there is a time.
            byTime.isReached(1.0, 72.hours) shouldBe true
            byTime.isReached(0.9, 72.hours) shouldBe false
            val byRatio = SeedingGoal(target, SeedingMinimum(ratio = 1.5))
            byRatio.isReached(1.4, 100.days) shouldBe false
            byRatio.isReached(1.5, 0.days) shouldBe true
        }

        test("the goal of the provider counts, with an own one for packs") {
            val provider = SeedingTarget(ratio = 2.0)
            val packs = SeedingTarget(ratio = 5.0)
            find(provider, packs)?.target shouldBe provider
            find(provider, packs, isPack = true)?.target shouldBe packs
            find(provider, isPack = true)?.target shouldBe provider
            find(provider, SeedingTarget(), isPack = true)?.target shouldBe provider
            find(provider, isPrivate = true)?.target shouldBe provider
        }

        test("public torrents have the goal of the client or a default") {
            find(client = SeedingTarget(ratio = 0.5))?.target shouldBe SeedingTarget(ratio = 0.5)
            find()?.target shouldBe SeedingTarget(ratio = 1.0, time = 7.days)
        }

        test("private torrents without a known goal are kept forever") {
            find(client = SeedingTarget(ratio = 0.5), isPrivate = true) shouldBe null
            find(isPrivate = null) shouldBe null
            val minimum = SeedingMinimum(time = 48.hours)
            val goal = find(minimum = minimum, isPrivate = true)
            goal shouldBe SeedingGoal(null, minimum)
            goal?.isReached(0.0, 47.hours) shouldBe false
            goal?.isReached(0.0, 48.hours) shouldBe true
        }

        test("settings without any value are no goal") {
            seedingTargetOf(null, null) shouldBe null
            seedingTargetOf(null, 90) shouldBe SeedingTarget(time = 90.minutes)
        }
    })
