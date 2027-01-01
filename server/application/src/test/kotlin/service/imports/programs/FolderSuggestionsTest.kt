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
package anystream.service.imports.programs

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeStrictlyIncreasing
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeGreaterThan
import io.kotest.matchers.shouldBe

class FolderSuggestionsTest :
    FunSpec({
        test("as many files as possible are checked, from all parts of the list") {
            for (size in listOf(0, 1, 49, 50)) List(size) { it }.spread(50) shouldBe List(size) { it }
            for (size in listOf(51, 99, 100, 1000)) {
                val checked = List(size) { it }.spread(50)
                checked shouldHaveSize 50
                checked.shouldBeStrictlyIncreasing()
                checked.first() shouldBe 0
                checked.last() shouldBeGreaterThan size * 9 / 10
            }
        }
    })
