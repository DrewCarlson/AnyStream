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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.api.SettingActionResult
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.things.FakeThings
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeGreaterThan
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds

internal enum class Device(
    val width: Int,
    val height: Int,
) {
    PHONE(390, 844),
    TABLET(1024, 768),
    TELEVISION(960, 540),
}

internal fun Device.show(content: @Composable () -> Unit) =
    ScreenFixture(
        width = width,
        height = height,
        isTelevision = this == Device.TELEVISION,
        hasTabs = false,
        screens = mapOf("screen" to content),
    )

internal fun nameRow(text: String = "Home Assistant"): SettingRow = FakeThings.row("name", "Name", SettingControl.Text(text, null), text)

class FormFrameTest :
    FunSpec({
        val events = mutableListOf<String>()

        fun Device.frame(
            hasChanges: Boolean = false,
            isBusy: Boolean = false,
            onBack: (() -> Unit)? = null,
            isLow: Boolean = false,
            rows: List<SettingRow> = listOf(nameRow()),
        ) = show {
            FormFrame(
                title = "Webhook",
                mainText = "Save",
                onMain = { events += "main" },
                onClose = { events += "close" },
                hasChanges = hasChanges,
                isBusy = isBusy,
                onBack = onBack,
                isLow = isLow,
            ) {
                FormFields(FakeThings.form("Webhook", rows, onSave = { events += "main" }))
            }
        }

        beforeTest { events.clear() }

        Device.entries.forEach { device ->
            test("the main button is always in sight on a ${device.name.lowercase()}") {
                device.frame(rows = FakeThings.rows).use { screen ->
                    val main = screen.boundsOf("Save")
                    main.bottom shouldBeLessThanOrEqual device.height.toFloat()
                    main.height shouldBeGreaterThan 45f
                    screen.click("Save")
                }
                events shouldBe listOf("main")
            }
        }

        Device.entries.forEach { device ->
            test("what a test found stays in sight above the button on a ${device.name.lowercase()}") {
                val long = List(40) { "The server can't find folder $it." }.joinToString("\n")
                listOf("It works.", long).forEach { text ->
                    listOf(true, false).forEach { isSuccessful ->
                        val form = FakeThings.form("Webhook", FakeThings.rows, testResult = SettingActionResult(isSuccessful, text))
                        device.show { FormSheet(form) }.use { screen ->
                            val result = screen.boundsOf(text)
                            result.top shouldBeGreaterThan device.height * 0.3f
                            result.bottom shouldBeLessThanOrEqual screen.boundsOf("Save").top
                            screen.boundsOf("Save").bottom shouldBeLessThanOrEqual device.height.toFloat()
                        }
                    }
                }
            }
        }

        test("a phone has the whole width, a tablet a dialog and a TV a panel at the right") {
            Device.PHONE.frame().use { screen ->
                screen.boundsOf("Save").width shouldBeGreaterThan 300f
                screen.names shouldContain "Close"
                screen.names shouldNotContain "Cancel"
            }
            Device.TABLET.frame().use { screen ->
                screen.boundsOf("Save").left shouldBeGreaterThan screen.boundsOf("Cancel").right
                screen.boundsOf("Save").width shouldBeLessThan 300f
            }
            Device.TELEVISION.frame().use { screen ->
                screen.boundsOf("Save").left shouldBeGreaterThan 530f
                screen.names shouldNotContain "Close"
            }
        }

        test("a low form stays at the bottom of a phone") {
            Device.PHONE.frame(isLow = true).use { screen -> screen.boundsOf("Close").top shouldBeGreaterThan 400f }
        }

        test("closing asks before changes are lost") {
            Device.PHONE.frame(hasChanges = true).use { screen ->
                screen.click("Close")
                screen.names shouldContain "Discard your changes?"
                events.shouldBeEmpty()
                screen.click("Keep editing")
                screen.names shouldNotContain "Discard your changes?"
                events.shouldBeEmpty()
                screen.click("Close")
                screen.click("Discard")
                events shouldBe listOf("close")
            }
        }

        test("on a TV the question starts with what keeps the changes") {
            Device.TELEVISION.frame(hasChanges = true).use { screen ->
                screen.goBack()
                screen.focused shouldBe "Keep editing"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Discard"
                screen.press(Key.DirectionCenter)
                events shouldBe listOf("close")
            }
        }

        test("without changes it closes at once") {
            Device.PHONE.frame().use { it.click("Close") }
            events shouldBe listOf("close")
        }

        test("nothing closes it while it is saved") {
            Device.TABLET.frame(isBusy = true).use { screen ->
                screen.click("Close")
                screen.click("Cancel")
                screen.click("Save")
                screen.goBack()
            }
            events.shouldBeEmpty()
        }

        test("Back leads to the step before") {
            Device.PHONE.frame(hasChanges = true, onBack = { events += "back" }).use { it.click("Back") }
            events shouldBe listOf("back")
        }

        test("a computer starts in the first field, saves with Enter and closes with Escape") {
            Device.TABLET.frame().use { screen ->
                screen.focused shouldBe "Name"
                screen.press(Key.Enter)
                screen.goBack()
            }
            events shouldBe listOf("main", "close")
        }

        test("a remote control gets to the main button with Right and back with Left") {
            Device.TELEVISION.frame(rows = listOf(FakeThings.rows.first { it.id == "choices" })).use { screen ->
                screen.focused shouldBe "Titles added"
                screen.press(Key.DirectionDown)
                screen.focused shouldBe "Playback started"
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Save"
                screen.press(Key.DirectionLeft)
                screen.focused shouldBe "Playback started"
            }
        }

        test("what is entered stays while the form is saved and refused") {
            var isBusy by mutableStateOf(false)
            Device.PHONE
                .show {
                    FormFrame("Webhook", "Save", { isBusy = true }, {}, hasChanges = true, isBusy = isBusy) {
                        FormFields(FakeThings.form("Webhook", listOf(nameRow(""))))
                    }
                }.use { screen ->
                    screen.enterText("Kitchen")
                    screen.click("Save")
                    isBusy = false
                    screen.advance(300.milliseconds)
                    screen.textOf("Name") shouldBe "Kitchen"
                }
        }

        test("beside a keyboard, the button of a phone that lies is above the fields") {
            ScreenFixture(
                width = 800,
                height = 360,
                isTelevision = false,
                hasTabs = false,
                screens = mapOf("screen" to { FormSheet(FakeThings.form("Webhook", listOf(nameRow("a")), onSave = { events += "main" })) }),
            ).use { screen ->
                screen.boundsOf("Save").bottom shouldBeLessThanOrEqual screen.fields
                    .single()
                    .boundsInRoot.top
                screen.click("Save")
                events shouldBe listOf("main")
            }
        }
    })
