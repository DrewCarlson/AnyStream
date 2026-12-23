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
package anystream.client

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList

class ViewingTimeHintsTest :
    FunSpec({
        suspend fun hintsFor(vararg minutesLeft: Int?) = flowOf(*minutesLeft).viewingTimeHints().toList().map { it.substringBefore(" of") }

        test("the user is told twice before the time is over") {
            hintsFor(null, 7, 6, 5, 4, 3, 2, 1, 0) shouldBe listOf("5 min", "1 min")
            hintsFor(3, 2) shouldBe listOf("3 min")
        }

        test("added time starts over") {
            hintsFor(2, 1, 16, 5) shouldBe listOf("2 min", "1 min", "5 min")
            hintsFor(4, null, 60) shouldBe listOf("4 min")
        }
    })
