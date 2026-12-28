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
package anystream.acquisition.migration

import anystream.models.api.ProgramPreviewGroup
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class ImportComparisonTest :
    FunSpec({
        test("nothing that was changed here is overwritten") {
            fun check(
                known: String,
                there: String,
                here: String,
                change: ValueChange,
                value: String,
                knownAfterwards: String,
            ) = withClue("$known, $there there, $here here") {
                val merged = merge(known, there, here)
                merged.change shouldBe change
                merged.value shouldBe value
                merged.known shouldBe knownAfterwards
            }

            check("a", "a", "a", ValueChange.NONE, "a", "a")
            check("a", "b", "b", ValueChange.NONE, "b", "b")
            check("a", "b", "a", ValueChange.THERE, "b", "b")
            check("a", "a", "b", ValueChange.HERE, "b", "a")
            check("a", "b", "c", ValueChange.BOTH, "c", "a")
        }

        test("a title is in the group that a person has to know of") {
            listOf(ValueChange.HERE, ValueChange.NONE).toGroup() shouldBe ProgramPreviewGroup.UNCHANGED
            listOf(ValueChange.BOTH, ValueChange.NONE).toGroup() shouldBe ProgramPreviewGroup.BOTH_CHANGED
            listOf(ValueChange.BOTH, ValueChange.THERE).toGroup() shouldBe ProgramPreviewGroup.CHANGED
        }

        test("another program is recognized by its movies and their ids") {
            val known = (1..20).associateWith { it + 100 }
            looksLikeOtherProgram(emptyMap(), known) shouldBe false
            looksLikeOtherProgram(known, known + (99 to 1)) shouldBe false
            looksLikeOtherProgram(known, known - 1 - 2) shouldBe false
            looksLikeOtherProgram(known, known - 1 - 2 - 3) shouldBe true
            looksLikeOtherProgram(known, emptyMap()) shouldBe true
            looksLikeOtherProgram(known, known.mapValues { it.value + 1 }) shouldBe true
        }

        test("texts of the other program are short and in one line") {
            "a\u0000b\nc\u001b[31m ".toCleanText() shouldBe "abc[31m"
            "x".repeat(1000).toCleanText().length shouldBe 500
        }
    })
