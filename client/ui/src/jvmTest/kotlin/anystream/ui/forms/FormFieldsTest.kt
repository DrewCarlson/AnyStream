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

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import anystream.models.api.NumberStyle
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingValue
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.SettingAmount
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingFormPresenter
import anystream.presentation.settings.pages.SettingFormProps
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.things.FakeThings
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.doubles.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.milliseconds

internal fun ScreenFixture.textOf(field: String): String = fields.first { it.name == field }.config[SemanticsProperties.EditableText].text

private fun SettingFormModel.with(
    errorCount: Int,
    rows: List<SettingRow> = this.rows,
) = SettingFormModel(id, title, null, rows, false, hasChanges, null, null, onSave, null, onDismiss, errorCount)

class FormFieldsTest :
    FunSpec({
        val inputs = mutableListOf<SettingInput>()
        val saves = mutableListOf<String>()

        fun values(): List<List<String>> = inputs.map { (it as SettingInput.Values).values }

        fun row(
            control: SettingControl,
            kind: FieldKind = FieldKind.TEXT,
            title: String = "Field",
            error: String? = null,
        ) = FakeThings.row(title, title, control, null, error = error, kind = kind) { inputs += it }

        fun Device.form(vararg rows: SettingRow) =
            show { FormSheet(FakeThings.form("Form", rows.toList(), onSave = { saves += "save" }).with(errorCount = 0)) }

        beforeTest {
            inputs.clear()
            saves.clear()
        }

        test("every kind of text has its keyboard") {
            FieldKind.URL.keyboard(ImeAction.Next).run {
                keyboardType shouldBe KeyboardType.Uri
                capitalization shouldBe KeyboardCapitalization.None
                autoCorrectEnabled shouldBe false
            }
            FieldKind.USERNAME.keyboard(ImeAction.Next).capitalization shouldBe KeyboardCapitalization.None
            FieldKind.PIN.keyboard(ImeAction.Done).keyboardType shouldBe KeyboardType.NumberPassword
            numberKeyboard(ImeAction.Done).keyboardType shouldBe KeyboardType.Decimal
        }

        test("a single choice is saved with one press") {
            val control = FakeThings.rows
                .first { it.id == "choice" }
                .control
                .shouldNotBeNull()
            Device.PHONE.form(row(control)).use { screen ->
                screen.names shouldNotContain "Save"
                screen.click("With quality")
            }
            values() shouldBe listOf(listOf("quality"))
            saves shouldBe listOf("save")
        }

        test("on a TV the only choice leads to the button that saves it") {
            val options = List(8) { SettingOption("$it", "Option $it") }
            val choice = SettingControl.Number(options, "3", amount = null, other = SettingAmount("9"), units = emptyList(), unit = null)
            Device.TELEVISION.form(row(choice)).use { screen ->
                screen.focused shouldBe "Option 3"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                values() shouldBe listOf(listOf("4"))
                screen.focused shouldBe "Save"
            }
        }

        test("a long list opens in the place of the form and leads back to its field") {
            val options = List(8) { SettingOption("$it", "Option $it") }
            Device.TELEVISION.form(row(SettingControl.Choice(options, "3"), title = "Color"), nameRow()).use { screen ->
                screen.focused shouldBe "Color"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Option 3"
                screen.names shouldNotContain "Name"
                screen.names shouldNotContain "Save"
                screen.press(Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Color"
                values() shouldBe listOf(listOf("4"))
                screen.press(Key.DirectionCenter)
                screen.goBack()
                screen.focused shouldBe "Color"
            }
            saves.shouldBeEmpty()
        }

        test("cancelling a long list brings back what was chosen before") {
            val options = List(8) { SettingOption("$it", "Option $it") }
            val fields = listOf(
                SettingField("name", SettingFieldType.TEXT, "Name", default = ""),
                SettingField("groups", SettingFieldType.CHOICES, "Groups", options = options),
            )
            val props = SettingFormProps(
                id = "form",
                title = "Form",
                fields = fields.map { FormField(it) },
                values = mapOf("groups" to SettingValue(values = listOf("0"), text = "Option 0", version = "")),
                onSave = { null },
                onClose = {},
                numbers = NumberStyle.English,
            )
            val presenter = SettingFormPresenter()
            var form: SettingFormModel? = null

            fun chosen() = (form?.rows?.last()?.control as SettingControl.Choices).selected
            Device.TABLET
                .show {
                    val model = presenter.model(props)
                    form = model
                    FormSheet(model)
                }.use { screen ->
                    fun choose(
                        option: String,
                        button: String,
                    ) {
                        screen.click("Groups")
                        screen.click(option)
                        screen.click(button)
                    }
                    choose("Option 3", "Cancel")
                    chosen() shouldBe listOf("0")
                    choose("Option 3", "Done")
                    chosen() shouldBe listOf("0", "3")
                    choose("Option 5", "Cancel")
                    chosen() shouldBe listOf("0", "3")
                }
        }

        test("several answers are sent in the order of the list") {
            val options = listOf("a", "b", "c").map { SettingOption(it, "Option $it") }
            Device.PHONE.form(row(SettingControl.Choices(options, listOf("c")))).use { screen ->
                screen.click("Option a")
                screen.click("Option c")
            }
            values() shouldBe listOf(listOf("a", "c"), emptyList())
        }

        test("only long lists have a search, and never on a TV") {
            val options = List(20) { SettingOption("$it", "Option $it") }
            Device.PHONE.form(row(SettingControl.Choices(options, emptyList()))).use { screen ->
                screen.enterText("19")
                screen.names shouldContain "Option 19"
                screen.names shouldNotContain "Option 1"
            }
            Device.TELEVISION.form(row(SettingControl.Choices(options, emptyList()))).use { it.fields.shouldBeEmpty() }
        }

        test("colors have names and tell which one is chosen") {
            Device.PHONE.form(FakeThings.rows.first { it.id == "color" }).use { screen ->
                screen.node("Blue").config[SemanticsProperties.Selected] shouldBe true
                screen.node("Green").config[SemanticsProperties.Selected] shouldBe false
            }
        }

        test("another number is entered after the last choice") {
            val number = FakeThings.rows.first { it.id == "number" }.control as SettingControl.Number
            Device.PHONE.form(row(number)).use { screen ->
                screen.fields.shouldBeEmpty()
                screen.click("25 GB")
                screen.click("Other…")
            }
            (inputs.first() as SettingInput.Values).values shouldBe listOf("25")
            (inputs.last() as SettingInput.Amounts).amounts shouldBe listOf(SettingAmount("25"))
        }

        test("a held button of a TV counts in larger steps") {
            var amount by mutableStateOf(SettingAmount("10"))
            Device.TELEVISION
                .show {
                    val control = SettingControl.Number(emptyList(), null, amount, amount, emptyList(), "seconds")
                    val row = FakeThings.row("wait", "Wait", control, null) { amount = (it as SettingInput.Amounts).amounts.single() }
                    FormSheet(FakeThings.form("Wait", listOf(row)).with(errorCount = 0))
                }.use { screen ->
                    screen.focused shouldBe "Wait"
                    screen.press(Key.DirectionRight)
                    screen.focused shouldBe "More"
                    screen.press(Key.DirectionCenter)
                    amount.text shouldBe "11"
                    screen.press(Key.DirectionCenter, holdFor = 1200.milliseconds)
                    amount.text.toDouble() shouldBeGreaterThan 60.0
                    screen.names shouldContain "seconds"
                }
        }

        test("a TV has its own keys for a PIN, which nobody can read") {
            var pin by mutableStateOf("")
            Device.TELEVISION
                .show {
                    val control = SettingControl.Secret(isSaved = false, entered = pin, isRemoved = false)
                    val row = FakeThings.row("pin", "PIN", control, null, kind = FieldKind.PIN) {
                        pin = (it as SettingInput.Values).values.single()
                    }
                    FormSheet(FakeThings.form("PIN", listOf(row)).with(errorCount = 0))
                }.use { screen ->
                    screen.focused shouldBe "1"
                    screen.press(Key.DirectionCenter)
                    screen.press(Key.DirectionRight)
                    screen.press(Key.DirectionCenter)
                    screen.press(Key.DirectionDown)
                    screen.press(Key.DirectionCenter)
                    pin shouldBe "125"
                    screen.names shouldContain "PIN, 3 digits"
                    screen.names shouldNotContain "125"
                    screen.press(Key.Seven)
                    screen.click("Delete the last digit")
                    pin shouldBe "125"
                    screen.press(Key.Zero, times = 10)
                    pin shouldBe "12500000"
                }
        }

        test("a saved password is only replaced on request") {
            Device.PHONE.form(row(SettingControl.Secret(isSaved = true, entered = "", isRemoved = false))).use { screen ->
                screen.fields.shouldBeEmpty()
                screen.names shouldContainAll listOf("Saved", "Replace", "Remove")
                screen.click("Replace")
                screen.enterText("secret")
                screen.textOf("Field") shouldBe "••••••"
            }
            values().last() shouldBe listOf("secret")
        }

        test("hours are chosen from two lists") {
            Device.PHONE.form(row(SettingControl.Hours(22 to 6, "All day"))).use { screen ->
                screen.click("To")
                screen.click("07:00")
                screen.click("All day")
            }
            values() shouldBe listOf(listOf("22:00-07:00"), listOf(""))
        }

        test("folders are opened one after the other") {
            var path by mutableStateOf("/media")
            val server = FormServer(link = null) { folder ->
                when (folder) {
                    "/media" -> FolderContent.Known(listOf("/media/movies", "/media/private"))
                    "/media/movies" -> FolderContent.Known(emptyList())
                    else -> FolderContent.Unreadable
                }
            }
            Device.TELEVISION
                .show {
                    val row = FakeThings.row("folder", "Folder", SettingControl.Folder(path, none = null), null) {
                        path = (it as SettingInput.Values).values.single()
                    }
                    CompositionLocalProvider(LocalFormServer provides server) {
                        FormSheet(FakeThings.form("Folder", listOf(row)).with(errorCount = 0))
                    }
                }.use { screen ->
                    screen.focused shouldBe "movies"
                    screen.names shouldContain "Use this folder"
                    screen.press(Key.DirectionCenter)
                    path shouldBe "/media/movies"
                    screen.names shouldContain "No folders in here"
                    screen.focused shouldBe "One folder up"
                    screen.press(Key.DirectionCenter)
                    screen.click("private")
                    screen.names shouldContain "The server can't read this folder."
                }
        }

        test("a path is written where folders can't be listed") {
            Device.PHONE.form(row(SettingControl.Folder("/media", none = null))).use { screen ->
                screen.enterText("/data")
            }
            values().last() shouldBe listOf("/data")
        }

        test("the folder around another one is found on every system") {
            parentFolder("/media/movies") shouldBe "/media"
            parentFolder("/media") shouldBe "/"
            parentFolder("/") shouldBe null
            parentFolder("C:\\media\\movies") shouldBe "C:\\media"
            parentFolder("C:\\media") shouldBe "C:\\"
            parentFolder("C:\\") shouldBe null
            folderName("/media/movies") shouldBe "movies"
            folderName("/") shouldBe "/"
        }

        test("a placeholder is put into the pattern") {
            Device.PHONE.form(FakeThings.rows.first { it.id == "pattern" }).use { screen ->
                screen.click("{Movie Title}, Title of the movie")
                screen.textOf("Movie file") shouldBe "{Movie Title} ({Release Year}){Movie Title}"
                screen.names shouldContain "Movie (2024).mkv"
            }
        }

        test("the first wrong field gets the focus after each try, also of a finger") {
            var count by mutableIntStateOf(0)
            val rows = listOf(nameRow(), row(SettingControl.Text("ftp://", null), title = "Address", error = "Wrong"))
            Device.PHONE.show { FormSheet(FakeThings.form("Form", rows).with(errorCount = count)) }.use { screen ->
                count = 1
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Address"
                screen.node("Address").config.getOrNull(SemanticsProperties.Error) shouldBe "Wrong"
            }
        }

        test("older texts of the model don't replace what is typed") {
            var saved by mutableStateOf("")
            Device.PHONE.show { FormSheet(FakeThings.form("Form", listOf(nameRow(saved))).with(errorCount = 0)) }.use { screen ->
                screen.enterText("a")
                screen.enterText("ab")
                saved = "a"
                screen.advance(100.milliseconds)
                screen.textOf("Name") shouldBe "ab"
                saved = "ab"
                screen.advance(100.milliseconds)
                saved = "Kitchen"
                screen.advance(100.milliseconds)
                screen.textOf("Name") shouldBe "Kitchen"
            }
        }

        test("a TV shows a code for phones beside a field, and none that only works on the server") {
            fun television(link: String?) =
                Device.TELEVISION.show {
                    CompositionLocalProvider(
                        LocalFormServer provides FormServer(link) { FolderContent.Unreadable },
                    ) { FormSheet(FakeThings.form("Form", listOf(nameRow())).with(errorCount = 0)) }
                }
            television("http://192.168.1.10/settings/account").use { it.names shouldContain "Or enter it on your phone" }
            television(link = null).use { it.names shouldNotContain "Or enter it on your phone" }
        }

        Device.entries.forEach { device ->
            FakeThings.rows.filter { it.isEnabled }.forEach { row ->
                test("${row.title} can be changed on a ${device.name.lowercase()}") {
                    device.show { FormSheet(FakeThings.form("Form", listOf(row))) }.use { screen ->
                        screen.names.isNotEmpty().shouldBeTrue()
                        if (device == Device.TELEVISION) {
                            screen.focused shouldNotBe null
                            screen.focused shouldNotBe "Remove"
                        }
                    }
                }
            }
        }

        test("a form with every field starts at the wrong one and all others can be reached with a remote control") {
            Device.TELEVISION.show { FormSheet(FakeThings.form) }.use { screen ->
                screen.focused shouldBe "Address"
                screen.moveTo("Switch", Key.DirectionUp)
                screen.moveTo("Movie file", Key.DirectionDown)
                screen.press(Key.DirectionRight)
                screen.focused shouldBe "Save"
            }
        }
    })
