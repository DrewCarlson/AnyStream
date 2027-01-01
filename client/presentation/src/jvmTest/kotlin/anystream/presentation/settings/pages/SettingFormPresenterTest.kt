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

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.api.SettingsAnswer
import anystream.models.api.NumberStyle
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingProblem
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.presentation.awaitModel
import anystream.presentation.present
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.StateFlow

class SettingFormPresenterTest :
    FunSpec({
        val name = SettingField("name", SettingFieldType.TEXT, "Name", default = "")
        val saves = mutableListOf<List<SettingChange>>()
        var closed = 0

        beforeTest {
            saves.clear()
            closed = 0
        }

        fun props(
            id: String = "kim",
            isNew: Boolean = false,
            values: Map<String, SettingValue> = emptyMap(),
            onTest: (suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>)? = null,
            onSave: suspend (List<SettingChange>) -> SettingRejection? = { null },
        ) = SettingFormProps(
            id = id,
            title = "Kim",
            fields = listOf(name, storage, key).map { FormField(it) },
            values = values,
            isNew = isNew,
            onSave = {
                saves += it
                onSave(it)
            },
            onTest = onTest,
            onClose = { closed += 1 },
            numbers = NumberStyle(',', '.'),
        )

        suspend fun StateFlow<Any>.await(isExpected: (SettingFormModel) -> Boolean = { true }) = awaitModel<SettingFormModel>(isExpected)

        test("an object of the client has the same rows, choices and checks") {
            present({ SettingFormPresenter().model(props(values = mapOf(storage.id to valueOf("25")))) }) { models ->
                val model = models.await()
                model.hasChanges shouldBe false
                model.onTest.shouldBeNull()
                model.rows.all { it.isEnabled } shouldBe true
                model.rows[0].control shouldBe SettingControl.Text("", null)
                model.rows[1].text shouldBe "25 GB"
                val choices = model.rows[1].control.shouldBeInstanceOf<SettingControl.Number>()
                choices.choices.map { it.title } shouldBe listOf("No limit", "25 GB", "2.000 GB")
                model.rows[2].text shouldBe "Not set"

                model.rows[1].onEdit(SettingInput.Amounts(SettingAmount("0,5")))
                val edited = models.await { it.hasChanges }
                edited.rows[1].range shouldBe "1 to 1.000.000 GB"
                edited.onSave()
                val wrong = models.await { it.rows[1].error != null }
                wrong.rows[1].error shouldBe "Enter 1 to 1.000.000 GB."
                saves.shouldBeEmpty()
                wrong.rows[1].onEdit(SettingInput.Amounts(SettingAmount("2,5")))
                models.await { it.rows[1].error == null }.onSave()
                models.await { !it.isBusy }
            }
            saves.single().map { it.id to it.value } shouldContainExactly listOf(storage.id to "2.5")
            closed shouldBe 1
        }

        test("nothing is saved without a change, except something new") {
            present({ SettingFormPresenter().model(props()) }) { it.await().onSave() }
            saves.shouldBeEmpty()
            closed shouldBe 1
            val missing = SettingRejection(listOf(SettingProblem(name.id, SettingProblemReason.INVALID, "Enter a name.")))
            present({ SettingFormPresenter().model(props(isNew = true) { missing }) }) { models ->
                models.await().onSave()
                val refused = models.await { it.rows[0].error != null && !it.isBusy }
                refused.rows[0].error shouldBe "Enter a name."
                refused.error.shouldBeNull()
            }
            saves.single().shouldBeEmpty()
            closed shouldBe 1
        }

        test("choosing what is saved already is no change") {
            present({ SettingFormPresenter().model(props(values = mapOf(storage.id to valueOf("25")))) }) { models ->
                models.await().rows[1].onEdit(SettingInput.Amounts(SettingAmount("30")))
                models.await { it.hasChanges }.rows[1].onEdit(SettingInput.Amounts(SettingAmount("25")))
                models.await { !it.hasChanges }.onSave()
            }
            saves.shouldBeEmpty()
            closed shouldBe 1
        }

        test("the result of a test is shown") {
            val tests = mutableListOf<String?>()
            val onTest = { changes: List<SettingChange> ->
                tests += changes.map { it.value }
                SettingsAnswer.Done(SettingActionResult(false, "No answer."))
            }
            present({ SettingFormPresenter().model(props(onTest = { onTest(it) })) }) { models ->
                models.await().rows[0].onEdit(SettingInput.Values("new"))
                models
                    .await { it.hasChanges }
                    .onTest
                    .shouldNotBeNull()
                    .invoke()
                models.await { it.testResult != null }.testResult?.text shouldBe "No answer."
            }
            tests shouldBe listOf("new")
            saves.shouldBeEmpty()
        }

        test("the next form is empty, and saving the one before doesn't close it") {
            val gate = CompletableDeferred<Unit>()
            val done = CompletableDeferred<Unit>()
            var id by mutableStateOf("kim")
            val onSave: suspend (List<SettingChange>) -> SettingRejection? = {
                gate.await()
                done.complete(Unit)
                null
            }
            present({ SettingFormPresenter().model(props(id = id, onSave = onSave)) }) { models ->
                models.await().rows[0].onEdit(SettingInput.Values("typed"))
                models.await { it.hasChanges }.onSave()
                models.await { it.isBusy }
                id = "sam"
                val next = models.await { it.id == "sam" }
                next.hasChanges shouldBe false
                next.isBusy shouldBe false
                next.rows[0].onEdit(SettingInput.Values("other"))
                gate.complete(Unit)
                done.await()
                models.await { it.hasChanges }.rows[0].control shouldBe SettingControl.Text("other", null)
            }
            saves.size shouldBe 1
            closed shouldBe 0
        }

        test("what was entered before can be brought back") {
            present({ SettingFormPresenter().model(props()) }) { models ->
                fun SettingFormModel.name() = (rows[0].control as SettingControl.Text).text
                val first = models.await().rows[0]
                val toNothing = first.onRemember()
                first.onEdit(SettingInput.Values("one"))
                val toOne = models.await { it.name() == "one" }.rows[0].onRemember()
                first.onEdit(SettingInput.Values("two"))
                models.await { it.name() == "two" }
                toOne()
                models.await { it.name() == "one" }.hasChanges shouldBe true
                toNothing()
                models.await { it.name().isEmpty() }.hasChanges shouldBe false
            }
        }
    })
