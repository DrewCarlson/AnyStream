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
package anystream.ui.forms

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.api.SettingOption
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.things.FakeThings
import anystream.presentation.settings.things.StepsEnd
import anystream.presentation.settings.things.StepsModel
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

class StepsScreenTest :
    FunSpec({
        val events = mutableListOf<String>()
        val steps = FakeThings.steps.copy(
            onSolve = { events += "solve" },
            onSkip = { events += "skip" },
            onBack = { events += "back" },
            onClose = { events += "close" },
        )

        fun choice(): StepsModel {
            val control = FakeThings.rows.first { it.id == "choice" }.control
            val row = FakeThings.row("choice", "Choice", control, null) { events += "edit" }
            val form = FakeThings.form("Which one?", listOf(row), onSave = { events += "next" })
            return steps.copy(form = form, isSingleChoice = true)
        }

        beforeTest { events.clear() }

        Device.entries.forEach { device ->
            test("a step tells what it is about on a ${device.name.lowercase()}") {
                device.show { StepsScreen(steps) }.use { screen ->
                    screen.names shouldContainAll listOf("Add webhook", "Step 2 of 3", "Which events?", "Titles added", "Next")
                    screen.click("Change address")
                    screen.click("Save anyway")
                }
                events shouldBe listOf("solve", "skip")
            }
        }

        test("a remote control gets to the ways out of a problem and to the main button") {
            Device.TELEVISION.show { StepsScreen(steps) }.use { screen ->
                val passed = List(6) {
                    screen.press(Key.DirectionDown)
                    screen.focused
                }
                passed shouldContain "Change address"
                passed.last() shouldBe "Next"
                screen.press(Key.DirectionUp)
                screen.press(Key.DirectionRight)
                screen.press(Key.Enter)
            }
            events shouldBe listOf("skip")
        }

        test("Back leads to the step before, without a question") {
            Device.PHONE.show { StepsScreen(steps) }.use { it.click("Back") }
            Device.TELEVISION.show { StepsScreen(steps) }.use { it.goBack() }
            events shouldBe listOf("back", "back")
        }

        test("the first step asks before it closes") {
            Device.PHONE.show { StepsScreen(steps.copy(index = 0, onBack = null)) }.use { screen ->
                screen.click("Close")
                events.shouldBeEmpty()
                screen.click("Discard")
            }
            events shouldBe listOf("close")
        }

        test("a single choice goes on by itself, but only on a TV") {
            Device.TELEVISION.show { StepsScreen(choice()) }.use { screen ->
                screen.names shouldNotContain "Next"
                screen.focused shouldBe "Simple"
                screen.press(Key.DirectionCenter)
            }
            events shouldBe listOf("edit", "next")
            events.clear()
            Device.PHONE.show { StepsScreen(choice()) }.use { screen ->
                screen.click("Simple")
                events shouldBe listOf("edit")
                screen.click("Next")
            }
            events shouldBe listOf("edit", "next")
        }

        Device.entries.forEach { device ->
            test("people are chosen by their name on a ${device.name.lowercase()}") {
                val kim = FakeThings.kim
                val control = SettingControl.Choice(
                    options = listOf(SettingOption("kim", kim.displayName), SettingOption("ann", "Ann")),
                    selected = "",
                    examples = mapOf("kim" to "kim_1", "ann" to "ann"),
                    people = mapOf("kim" to kim, "ann" to kim),
                )
                val row = FakeThings.row("person", "Who is it?", control, null) { events += "edit" }
                val form = FakeThings.form("Who is it?", listOf(row), onSave = { events += "next" })
                val step = steps.copy(form = form, mainText = "Ask to join", index = 2, isSingleChoice = false, problem = null)
                device.show { StepsScreen(step) }.use { screen ->
                    screen.names shouldContainAll listOf("Kim", "Ann")
                    screen.click(kim.displayName)
                    screen.click("Ask to join")
                }
                events shouldBe listOf("edit", "next")
            }
        }

        test("the focus moves to the next step") {
            var model by mutableStateOf(choice())
            Device.TELEVISION.show { StepsScreen(model) }.use { screen ->
                screen.focused shouldBe "Simple"
                model = steps.copy(index = 2, problem = null)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Titles added"
            }
        }

        test("what is only shown once isn't closed before it was copied") {
            val end = FakeThings.lastStep.end!!
            val last = steps.copy(end = StepsEnd(end.title, end.text, end.secret, onDone = { events += "done" }))
            Device.PHONE.show { StepsScreen(last) }.use { screen ->
                screen.names shouldContainAll listOf("Webhook added", end.secret!!, "Copy")
                screen.click("Close")
                screen.names shouldContain "Have you copied it?"
                screen.click("Go back")
                events.shouldBeEmpty()
                screen.click("Done")
            }
            events shouldBe listOf("done")
        }

        test("a TV shows codes for what is copied elsewhere") {
            Device.TELEVISION.show { StepsScreen(FakeThings.lastStep) }.use { screen ->
                screen.names shouldContain "Scan it to copy it on your phone."
                screen.focused shouldBe "Done"
            }
        }
    })
