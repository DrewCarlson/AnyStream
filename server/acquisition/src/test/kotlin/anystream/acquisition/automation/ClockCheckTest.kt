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
package anystream.acquisition.automation

import anystream.acquisition.TestClock
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours

private const val SITE = "site.test"

class ClockCheckTest :
    FunSpec({
        test("only a clock that is more than a day off is wrong") {
            val clock = TestClock()
            val check = ClockCheck(clock)
            check.isWrong shouldBe false
            for (difference in listOf(23.hours, (-23).hours)) {
                check.report(SITE, clock.now() + difference)
                check.isWrong shouldBe false
            }
            for (difference in listOf(25.hours, (-25).hours, 730.days, (-730).days)) {
                check.report(SITE, clock.now() + difference)
                check.isWrong shouldBe true
            }
            check.report(SITE, clock.now())
            check.isWrong shouldBe false
        }

        test("a corrected clock is right again without another answer") {
            val clock = TestClock()
            val check = ClockCheck(clock)
            check.report(SITE, clock.now() + 730.days)
            clock.advance(730.days)
            check.isWrong shouldBe false
        }

        test("one server with a wrong clock stops nothing as long as another one agrees") {
            val clock = TestClock()
            val check = ClockCheck(clock)
            check.report("wrong.test", clock.now() - 730.days)
            check.isWrong shouldBe true
            check.report(SITE, clock.now())
            check.isWrong shouldBe false
            check.report("wrong.test", clock.now() - 730.days)
            check.isWrong shouldBe false
            // Now it's the clock of this server, and what others have said before doesn't count.
            clock.advance(730.days)
            check.report("other.test", clock.now() - 730.days)
            check.isWrong shouldBe true
        }

        test("an old answer isn't a different one after the computer has slept") {
            val clock = TestClock()
            val check = ClockCheck(clock)
            check.report(SITE, clock.now())
            clock.advance(3.days)
            check.isWrong shouldBe false
        }
    })
