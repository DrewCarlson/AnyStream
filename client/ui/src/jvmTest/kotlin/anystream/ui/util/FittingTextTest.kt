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
package anystream.ui.util

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class FittingTextTest :
    FunSpec({
        test("text that fits stays as it is") {
            val value = TextFieldValue("12345", TextRange(2), composition = TextRange(0, 2))
            value.fittingInto(5) shouldBe value
        }

        test("the start of a long paste is kept") {
            val text = "a".repeat(1_000)
            TextFieldValue(text + "b", TextRange(1_001)).fittingInto(1_000) shouldBe TextFieldValue(text, TextRange(1_000))
        }

        test("a paste between other text only loses its own end") {
            TextFieldValue("ab12345cd", TextRange(7)).fittingInto(6) shouldBe TextFieldValue("ab12cd", TextRange(4))
        }

        test("the rest is taken from the end when the cursor is at the start") {
            TextFieldValue("12345", TextRange(1)).fittingInto(3) shouldBe TextFieldValue("234", TextRange(0))
        }

        test("an emoji isn't cut into halves") {
            TextFieldValue("ab\uD83D\uDE00", TextRange(4)).fittingInto(3) shouldBe TextFieldValue("ab", TextRange(2))
        }
    })
