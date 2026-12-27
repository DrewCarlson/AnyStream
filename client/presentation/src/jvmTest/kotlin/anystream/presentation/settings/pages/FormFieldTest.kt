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

import anystream.models.api.NumberStyle
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.flow.StateFlow

class FormFieldTest :
    FunSpec({
        val style = SettingField(
            "style",
            SettingFieldType.CHOICE,
            "Style",
            default = "simple",
            options = listOf(SettingOption("simple", "Simple"), SettingOption("own", "Own")),
        )
        val tint = SettingField(
            "tint",
            SettingFieldType.CHOICE,
            "Color",
            default = "#ff0000",
            options = listOf(SettingOption("#ff0000", "Red"), SettingOption("#0000ff", "Blue")),
        )
        val name = SettingField("name", SettingFieldType.TEXT, "Name", default = "")
        val again = SettingField("again", SettingFieldType.TEXT, "Again", default = "")
        val secret = SettingField("secret", SettingFieldType.SECRET, "Secret")
        val saves = mutableListOf<List<SettingChange>>()

        beforeTest { saves.clear() }

        fun run(
            vararg fields: FormField,
            values: Map<String, SettingValue> = emptyMap(),
            onSave: suspend (List<SettingChange>) -> SettingRejection? = { null },
            onSaveAnyway: (suspend (List<SettingChange>) -> SettingRejection?)? = null,
            block: suspend StateFlow<Any>.() -> Unit,
        ) {
            val props = SettingFormProps(
                id = "form",
                title = "Form",
                fields = fields.toList(),
                values = values,
                isNew = true,
                onSave = {
                    saves += it
                    onSave(it)
                },
                onClose = {},
                numbers = NumberStyle.English,
                mainText = "Test and save",
                onSaveAnyway = onSaveAnyway,
            )
            present({ SettingFormPresenter().model(props) }) { it.block() }
        }

        suspend fun StateFlow<Any>.await(isExpected: (SettingFormModel) -> Boolean = { true }) = awaitModel<SettingFormModel>(isExpected)

        test("examples, colors and names of files have their own controls") {
            run(
                FormField(style, examples = mapOf("simple" to "a.mkv")),
                ColorField(tint),
                FileNameField(name, placeholders = emptyList(), example = "Movie.mkv", error = "Unknown."),
            ) {
                val model = await()
                model.mainText shouldBe "Test and save"
                model.rows[0]
                    .control
                    .shouldBeInstanceOf<SettingControl.Choice>()
                    .examples shouldBe mapOf("simple" to "a.mkv")
                model.rows[1]
                    .control
                    .shouldBeInstanceOf<SettingControl.Color>()
                    .selected shouldBe "#ff0000"
                model.rows[2].control.shouldBeInstanceOf<SettingControl.FileName>().run {
                    example shouldBe "Movie.mkv"
                    error shouldBe "Unknown."
                }
                model.rows[2].isRequired shouldBe true
            }
        }

        test("checks get the present answers of all fields") {
            val check = { value: String, all: Map<String, List<String>> ->
                "The names aren't the same.".takeIf { value != all["name"]?.first() }
            }
            run(FormField(name, FieldKind.USERNAME), FormField(again, check = check)) {
                await().rows[0].onEdit(SettingInput.Values(" kim "))
                await().onSave()
                val wrong = await { it.firstError != null }
                wrong.firstError shouldBe "again"
                wrong.errorCount shouldBe 1
                wrong.rows[0].kind shouldBe FieldKind.USERNAME
                wrong.rows[1].error shouldBe "The names aren't the same."
                wrong.rows[1].onEdit(SettingInput.Values("kim"))
                await { it.firstError == null }.onSave()
                await { saves.isNotEmpty() }
            }
            saves.single().map { it.value?.trim() } shouldBe listOf("kim", "kim")
        }

        test("a saved secret is enough where one is required") {
            val field = FormField(secret, isRequired = true)
            run(field, values = mapOf("secret" to SettingValue(hasValue = true, text = "Saved", version = "1"))) {
                await().onSave()
                await { saves.isNotEmpty() }
            }
            saves.single().shouldBeEmpty()
            run(field) {
                await().onSave()
                await { it.firstError != null }.rows[0].error shouldBe "This can't be empty."
            }
            saves.size shouldBe 1
        }

        test("saving in spite of a problem is offered after it") {
            var isSaved = false
            run(
                FormField(name),
                onSave = { SettingRejection(emptyList()) },
                onSaveAnyway = {
                    isSaved = true
                    null
                },
            ) {
                await().onSaveAnyway.shouldBeNull()
                await().onSave()
                await { it.onSaveAnyway != null }.onSaveAnyway.shouldNotBeNull().invoke()
                await { isSaved }
            }
        }

        test("the values of a form are what was saved and the changes to it") {
            val fields = listOf(style, name, secret, tint).map { FormField(it) }
            val saved = mapOf("name" to SettingValue("Kim", text = "Kim", version = "1"))
            val values = FormValues(fields, saved, listOf(SettingChange("style", "own"), SettingChange("secret", null)))
            values.text("name") shouldBe "Kim"
            values.text("style") shouldBe "own"
            values.text("tint") shouldBe "#ff0000"
            values.isChanged("secret") shouldBe true
            values.text("secret") shouldBe ""
            values.isAnyChanged("name", "tint") shouldBe false
            FormValues(fields, saved, listOf(SettingChange("name", null))).text("name") shouldBe ""
        }
    })
