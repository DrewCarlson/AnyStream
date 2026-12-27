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
package anystream.presentation.settings.pages

import anystream.models.api.CheckedSetting
import anystream.models.api.NumberStyle
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingUnit
import anystream.models.api.SettingValue
import anystream.models.api.check
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import io.kotest.matchers.types.shouldBeInstanceOf

/** What the server gets and says about it. */
private fun SettingField.checkInput(
    input: SettingInput,
    options: List<SettingOption>,
    numbers: NumberStyle,
): CheckedSetting = copy(options = options).check(presentValues(input, saved = null, numbers).orEmpty(), numbers)

class SettingInputsTest :
    FunSpec({
        val english = NumberStyle.English
        val german = NumberStyle(',', '.')

        fun SettingField.enter(
            text: String,
            unit: SettingUnit? = null,
            numbers: NumberStyle = english,
        ) = checkInput(SettingInput.Amounts(SettingAmount(text, unit)), options, numbers).run { problem ?: value }

        test("numbers are sent with a period, whatever was typed") {
            delay.enter("0.5") shouldBe "0.5"
            delay.enter("0,5") shouldBe "0.5"
            delay.enter("0,5", numbers = german) shouldBe "0.5"
            storage.enter("1.000", numbers = german) shouldBe "1000"
            storage.enter("1,000") shouldBe "1000"
            storage.enter("0") shouldBe "0"
            delay.enter("61") shouldBe "Enter 0 to 60 seconds."
            delay.enter("soon") shouldBe "Enter 0 to 60 seconds."
            delay.enter("") shouldBe "Enter 0 to 60 seconds."
            storage.enter("0,5", numbers = german) shouldBe "Enter 1 to 1.000.000 GB."
        }

        test("durations are sent in seconds of the chosen unit") {
            interval.enter("1,5", SettingUnit.DAYS) shouldBe "129600"
            interval.enter("12", SettingUnit.HOURS) shouldBe "43200"
            interval.enter("0", SettingUnit.HOURS) shouldBe "0"
            // Not Off, which only 0 is.
            interval.enter("0.0000001", SettingUnit.HOURS) shouldBe "Enter 1 hour to 30 days."
            storage.enter("0.0004") shouldBe "Enter 1 to 1,000,000 GB."
            interval.enter("31", SettingUnit.DAYS) shouldBe "Enter 1 hour to 30 days."
            retryDelays
                .checkInput(
                    SettingInput.Amounts(listOf(SettingAmount("1.5", SettingUnit.MINUTES), SettingAmount("2", SettingUnit.HOURS))),
                    emptyList(),
                    english,
                ).values shouldBe listOf("90", "7200")
        }

        fun SettingField.number(
            value: String,
            input: SettingInput? = null,
            numbers: NumberStyle = english,
        ) = controlOf(SettingValue(value, text = "", version = ""), input, numbers).shouldBeInstanceOf<SettingControl.Number>()

        test("useful values have names, and the present one is always among them") {
            val control = interval.number("${3 * DAY}")
            control.choices.map { it.title } shouldBe listOf("Off", "Every 12 hours", "Every day", "Every 3 days", "Every week")
            control.selected shouldBe "${3 * DAY}"
            control.amount.shouldBeNull()
            control.other shouldBe SettingAmount("3", SettingUnit.DAYS)
            control.units shouldBe listOf(SettingUnit.HOURS, SettingUnit.DAYS)
            control.unit.shouldBeNull()

            storage.number("0", numbers = german).run {
                choices.map { it.title } shouldBe listOf("No limit", "25 GB", "2.000 GB")
                // No limit isn't a number that somebody would correct.
                other shouldBe SettingAmount("1")
                unit shouldBe "GB"
            }
        }

        test("another value has a field with the range") {
            val typed = SettingAmount("61")
            val control = storage.number("25", SettingInput.Amounts(typed))
            control.selected.shouldBeNull()
            control.amount shouldBe typed
            control.hasNumberField shouldBe true
            storage.number("25").hasNumberField shouldBe false

            val field = delay.number("2.5", numbers = german)
            field.choices shouldBe emptyList()
            field.amount shouldBe SettingAmount("2,5")
            field.unit shouldBe "seconds"
            field.hasNumberField shouldBe true
            delay.copy(unit = "LUX").number("2").unit shouldBe "LUX"
        }

        test("lists have an amount for each entry") {
            val control = retryDelays.controlOf(listOfValues("30", "5400"), null, german).shouldBeInstanceOf<SettingControl.Entries>()
            control.entries shouldBe listOf(SettingAmount("30", SettingUnit.SECONDS), SettingAmount("90", SettingUnit.MINUTES))
            interval.number("5400", numbers = german).other shouldBe SettingAmount("1,5", SettingUnit.HOURS)
            interval.number("91800").other shouldBe SettingAmount("25.5", SettingUnit.HOURS)
            control.none.shouldBeNull()
            val addresses = networks.controlOf(listOfValues("10.0.0.0/8"), null, german).shouldBeInstanceOf<SettingControl.Entries>()
            addresses.entries shouldBe listOf(SettingAmount("10.0.0.0/8"))
            addresses.isNumber shouldBe false
            addresses.none shouldBe "None"
            networks.checkInput(SettingInput.Amounts(emptyList()), emptyList(), english).values shouldBe emptyList()
            networks.checkInput(SettingInput.Amounts(SettingAmount("10.0.0.0/8")), emptyList(), english).value shouldBe "10.0.0.0/8"
        }

        test("choices come from the server, and one that is gone is still shown") {
            val options = listOf(SettingOption("gpu0", "Card A"))
            val gone = SettingValue("gpu1", text = "Card B", options = options, version = "1")
            card.controlOf(gone, null, english) shouldBe
                SettingControl.Choice(
                    listOf(SettingOption("", "Least busy"), SettingOption("gpu0", "Card A"), SettingOption("gpu1", "Card B")),
                    "gpu1",
                )
            card.describe(gone, english) shouldBe "Card B"
            card.checkInput(SettingInput.Values("gpu0"), options, english).value shouldBe "gpu0"
            card.checkInput(SettingInput.Values("gpu2"), options, english).isValid shouldBe false
            SettingControl.Choices(List(11) { SettingOption("$it", "$it") }, emptyList()).isSearchable shouldBe false
            SettingControl.Choices(List(12) { SettingOption("$it", "$it") }, emptyList()).isSearchable shouldBe true
        }

        test("hours, texts and folders") {
            val hours = SettingField("h", SettingFieldType.TIME_RANGE, "Hours", named = listOf(SettingOption("", "All day")))
            hours.controlOf(valueOf("22:00-06:00"), null, english) shouldBe SettingControl.Hours(22 to 6, "All day")
            hours.controlOf(valueOf(""), null, english) shouldBe SettingControl.Hours(null, "All day")
            hours.describe(valueOf(""), english) shouldBe "All day"
            user.controlOf(valueOf("kim"), null, english) shouldBe SettingControl.Text("kim", null)
            val folder = SettingField("f", SettingFieldType.FOLDER, "Folder", named = listOf(SettingOption("", "None")))
            folder.controlOf(valueOf(""), null, english) shouldBe SettingControl.Folder("", "None")
        }

        test("a secret is never shown, and what was entered isn't in texts for logs") {
            val saved = SettingValue(hasValue = true, text = "Saved", version = "1")
            key.controlOf(saved, null, english).shouldBeInstanceOf<SettingControl.Secret>().run {
                isSaved shouldBe true
                entered shouldBe ""
            }
            val input = SettingInput.Values("hunter2")
            val control = key.controlOf(saved, input, english).shouldBeInstanceOf<SettingControl.Secret>()
            control.entered shouldBe "hunter2"
            listOf(input, control, SettingDraft(input, saved), SettingInput.Amounts(SettingAmount("hunter2"))).forEach {
                "$it" shouldNotContain "hunter2"
            }
            key
                .controlOf(saved, SettingInput.Default, english)
                .shouldBeInstanceOf<SettingControl.Secret>()
                .isRemoved shouldBe true
            key.describe(saved, english) shouldBe "Saved"
        }

        test("unknown types show the text of the server") {
            color.controlOf(valueOf("red").copy(text = "Red"), null, english) shouldBe SettingControl.Unsupported("Red")
            color.describe(valueOf("red").copy(text = "Red"), english) shouldBe "Red"
            color.controlOf(null, null, english).shouldBeNull()
            val colors = SettingField("theme.colors", SettingFieldType.LIST, "Colors", defaults = listOf("blue"), itemType = null)
            colors.controlOf(listOfValues("red").copy(text = "Red"), null, english) shouldBe SettingControl.Unsupported("Red")
            colors.describe(listOfValues("red").copy(text = "Red"), english) shouldBe "Red"
            colors.isChanged(listOfValues("red")) shouldBe false
        }

        test("a setting is changed when it isn't at its default") {
            delay.isChanged(valueOf("2")) shouldBe false
            delay.isChanged(valueOf("2.5")) shouldBe true
            delay.isChanged(null) shouldBe false
            codecs.isChanged(listOfValues("hevc", "h264")) shouldBe false
            codecs.isChanged(listOfValues()) shouldBe true
            retryDelays.isChanged(listOfValues("120", "30")) shouldBe true
            key.isChanged(SettingValue(hasValue = true, text = "Saved", version = "1")) shouldBe false
            color.isChanged(valueOf("red")) shouldBe false
            interval.describeDefault(english) shouldBe "Every day"
            codecs.describeDefault(english) shouldBe "All codecs"
            key.describeDefault(english).shouldBeNull()
        }
    })
