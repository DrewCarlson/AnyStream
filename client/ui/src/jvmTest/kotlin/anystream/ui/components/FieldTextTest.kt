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
package anystream.ui.components

import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.text.TextRange
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.random.Random

/** Answers what it was told, in the same order and as late as a test wants. */
private class LateModel(
    val field: FieldText,
) {
    private val waiting = ArrayDeque<String>()
    var value = ""
        private set

    fun type(text: String) {
        field.state.setTextAndPlaceCursorAtEnd(text)
        field.report(waiting::add)
    }

    /** @param count more than one when the first ones are left out. */
    fun answer(count: Int = 1) {
        repeat(count) { waiting.removeFirstOrNull()?.let { value = it } }
        field.show(value)
    }

    fun answerAll() {
        while (waiting.isNotEmpty()) answer()
    }

    fun change(text: String) {
        value = text
        field.show(text)
    }
}

class FieldTextTest :
    FunSpec({
        fun FieldText.text() = state.text.toString()

        test("late answers don't replace what was typed since") {
            val model = LateModel(FieldText(""))
            listOf("a", "ab", "abc").forEach(model::type)
            model.answer()
            model.type("abcd")
            model.field.text() shouldBe "abcd"
            model.answerAll()
            model.field.text() shouldBe "abcd"
        }

        test("a letter that was deleted and typed again stays") {
            val model = LateModel(FieldText(""))
            listOf("a", "", "a").forEach(model::type)
            model.answer()
            model.answer()
            model.field.text() shouldBe "a"
            model.type("ab")
            model.answerAll()
            model.field.text() shouldBe "ab"
        }

        test("nothing gets lost, however late the answers are") {
            val random = Random(5)
            repeat(300) {
                val model = LateModel(FieldText(""))
                var typed = ""
                repeat(60) {
                    typed = if (random.nextInt(3) == 0) typed.dropLast(random.nextInt(3)) else typed + "ab"[random.nextInt(2)]
                    model.type(typed)
                    repeat(random.nextInt(3)) { model.answer(count = random.nextInt(1, 4)) }
                    model.field.text() shouldBe typed
                }
                model.answerAll()
                model.field.settle()
                model.field.text() shouldBe typed
                model.value shouldBe typed
                model.change("")
                model.field.text() shouldBe ""
            }
        }

        test("a new text from outside replaces what was typed, with the cursor at its end") {
            val model = LateModel(FieldText("old"))
            model.type("older")
            model.answerAll()
            model.change("new")
            model.field.text() shouldBe "new"
            model.field.state.selection shouldBe TextRange(3)
        }

        test("a form that is emptied isn't taken for a late answer") {
            val model = LateModel(FieldText(""))
            listOf("a", "", "a").forEach(model::type)
            model.answer(count = 3)
            model.change("")
            model.field.settle()
            model.field.text() shouldBe ""
        }
    })
