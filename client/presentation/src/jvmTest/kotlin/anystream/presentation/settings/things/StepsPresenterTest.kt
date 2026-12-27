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
package anystream.presentation.settings.things

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.models.api.NumberStyle
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.SettingProblem
import anystream.models.api.SettingProblemReason
import anystream.models.api.SettingRejection
import anystream.presentation.awaitModel
import anystream.presentation.present
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withTimeout
import kotlin.time.Duration.Companion.minutes

private val SettingRow.entered: String? get() = (control as? SettingControl.Text)?.text

class StepsPresenterTest :
    FunSpec({
        val kind = FormField(
            SettingField(
                "kind",
                SettingFieldType.CHOICE,
                "Kind",
                default = "json",
                options = listOf(SettingOption("json", "Other apps"), SettingOption("chat", "Chat")),
            ),
        )
        val address = FormField(
            SettingField("address", SettingFieldType.TEXT, "Address", default = ""),
            isRequired = true,
            requiredText = "Enter an address.",
        )
        val token = FormField(SettingField("token", SettingFieldType.SECRET, "Token"), isRequired = true)
        val name = FormField(SettingField("name", SettingFieldType.TEXT, "Name", default = ""), maxLength = 5)

        var problem: StepProblem? = null
        var beforeTested: suspend () -> Unit = {}
        var isOpen by mutableStateOf(true)
        var result: suspend () -> StepsResult = { StepsResult.Done() }
        var closed = 0
        val tested = mutableListOf<List<SettingChange>>()
        val finished = mutableListOf<List<SettingChange>>()
        val late = mutableListOf<String>()

        beforeTest {
            problem = null
            beforeTested = {}
            isOpen = true
            result = { StepsResult.Done() }
            closed = 0
            listOf(tested, finished, late).forEach { it.clear() }
        }

        fun steps(values: FormValues) =
            listOfNotNull(
                FormStep("kind", "What gets the messages?", fields = listOf(kind)),
                FormStep("token", "Which token?", fields = listOf(token)).takeIf { values.text("kind") == "chat" },
                FormStep("address", "Where should they go?", fields = listOf(address)) { changes ->
                    tested += changes
                    beforeTested()
                    problem
                },
                FormStep("name", "What is it called?", fields = listOf(name)),
            )

        fun props(isOneForm: Boolean = false) =
            StepsProps(
                id = "new",
                title = "Add webhook",
                steps = ::steps,
                finish = "Add webhook",
                onFinish = {
                    finished += it
                    result()
                },
                onClose = { closed += 1 },
                isOneForm = isOneForm,
                onLateProblem = { late += it },
                numbers = NumberStyle.English,
            )

        fun run(
            isOneForm: Boolean = false,
            block: suspend StateFlow<Any>.() -> Unit,
        ) {
            val presenter = StepsPresenter()
            present({ if (isOpen) presenter.model(props(isOneForm)) else "Left" }) { it.block() }
        }

        suspend fun StateFlow<Any>.await(isExpected: (StepsModel) -> Boolean = { true }) = awaitModel<StepsModel>(isExpected)

        fun StepsModel.enter(
            id: String,
            value: String,
        ) = form.rows.first { it.id == id }.onEdit(SettingInput.Values(value))

        fun List<SettingChange>.texts() = map { it.id to it.value }

        test("the steps follow the answers, and everything entered stays") {
            run {
                val first = await()
                first.count shouldBe 3
                first.isSingleChoice shouldBe true
                first.onBack.shouldBeNull()
                first.isUnsaved shouldBe false
                first.form.title shouldBe "What gets the messages?"
                first.mainText shouldBe "Next"
                // Like the TV, which goes on with the press on a choice.
                first.enter("kind", "chat")
                first.form.onSave()
                val token = await { it.index == 1 }
                token.count shouldBe 4
                token.isUnsaved shouldBe true
                token.form.rows.map { it.id } shouldBe listOf("token")
                token.enter("token", "abc")
                token.form.onSave()
                await { it.index == 2 }.enter("address", "http://home")
                await { it.form.rows[0].entered == "http://home" }.form.onSave()
                val last = await { it.index == 3 }
                last.mainText shouldBe "Add webhook"
                last.isSingleChoice shouldBe false
                last.onBack.shouldNotBeNull().invoke()
                await { it.index == 2 }.form.rows[0].entered shouldBe "http://home"
                await().form.onSave()
                await { it.index == 3 }.enter("name", "Home")
                await().form.onSave()
                await { closed == 1 }
            }
            finished.single().texts() shouldContainExactly
                listOf("kind" to "chat", "token" to "abc", "address" to "http://home", "name" to "Home")
            tested.first().texts() shouldContainExactly listOf("kind" to "chat", "token" to "abc", "address" to "http://home")
        }

        test("a step with something missing isn't left") {
            run {
                await().form.onSave()
                await { it.index == 1 }.form.onSave()
                val missing = await { it.form.errorCount == 1 }
                missing.index shouldBe 1
                missing.form.rows[0].error shouldBe "Enter an address."
                missing.enter("address", " ")
                await { it.form.rows[0].error == null }.form.onSave()
                await { it.form.errorCount == 2 }.form.rows[0].error shouldBe "Enter an address."
                await().enter("address", "http://home")
                await().form.onSave()
                await { it.index == 2 }.enter("name", "Too long")
                await().form.onSave()
                await { it.form.rows[0].error != null }.form.rows[0].error shouldBe "Enter at most 5 characters."
            }
            finished.shouldBeEmpty()
        }

        test("a problem leads to the step that solves it, or is ignored") {
            problem = StepProblem("No answer.", backTo = "kind", backText = "Change kind", skipText = "Save anyway")
            run {
                await().form.onSave()
                await { it.index == 1 }.enter("address", "http://home")
                await().form.onSave()
                val failed = await { it.problem != null }
                failed.index shouldBe 1
                failed.problem?.text shouldBe "No answer."
                failed.onSolve.shouldNotBeNull().invoke()
                val back = await { it.index == 0 }
                back.problem.shouldBeNull()
                back.form.onSave()
                await { it.index == 1 }.form.onSave()
                await { it.problem != null }.enter("address", "http://other")
                await { it.problem == null }.form.onSave()
                await { it.problem != null }.onSkip.shouldNotBeNull().invoke()
                await { it.index == 2 }.problem.shouldBeNull()
            }
            tested.size shouldBe 3
        }

        test("what the server refuses is shown at its field") {
            result = {
                StepsResult.Refused(SettingRejection(listOf(SettingProblem("address", SettingProblemReason.INVALID, "Unknown host."))))
            }
            run {
                await().form.onSave()
                await { it.index == 1 }.enter("address", "http://home")
                await().form.onSave()
                await { it.index == 2 }.form.onSave()
                val refused = await { it.index == 1 && !it.form.isBusy }
                refused.form.rows[0].error shouldBe "Unknown host."
                refused.form.rows[0].entered shouldBe "http://home"
            }
            closed shouldBe 0
        }

        test("the secret at the end stays until it was seen, and isn't in texts") {
            var seen = 0
            result = { StepsResult.Done(StepsEnd("Added", "Copy the secret.", secret = "s3cret", onDone = { seen += 1 })) }
            run(isOneForm = true) {
                val form = await()
                form.count shouldBe 1
                form.isSingleChoice shouldBe false
                form.form.title shouldBe "Add webhook"
                form.mainText shouldBe "Add webhook"
                form.form.rows.map { it.id } shouldBe listOf("kind", "address", "name")
                form.enter("kind", "chat")
                await { it.form.rows.size == 4 }.enter("token", "abc")
                await().enter("address", "http://home")
                await().form.onSave()
                val end = await { it.end != null }
                end.isUnsaved shouldBe false
                end.toString() shouldNotContain "s3cret"
                end.onClose()
                closed shouldBe 0
                end.end
                    .shouldNotBeNull()
                    .run {
                        secret shouldBe "s3cret"
                        onDone()
                    }
            }
            seen shouldBe 1
            closed shouldBe 1
            tested.size shouldBe 1
        }

        test("closing doesn't stop what was started, and problems are still told") {
            val gate = CompletableDeferred<Unit>()
            beforeTested = { gate.await() }
            problem = StepProblem("It was too late.")
            run(isOneForm = true) {
                await().enter("address", "http://home")
                await().form.onSave()
                await { tested.isNotEmpty() && it.form.isBusy && it.canClose }.onClose()
                closed shouldBe 1
                gate.complete(Unit)
                await { late.isNotEmpty() }
            }
            late shouldBe listOf("It was too late.")
            closed shouldBe 1
        }

        fun secretAfter(gate: CompletableDeferred<Unit>): suspend () -> StepsResult =
            {
                gate.await()
                StepsResult.Done(StepsEnd("Added", "Copy it.", secret = "s3cret", lostText = "Nobody saw the secret."))
            }

        test("nothing is closed while the answer can have a secret") {
            val gate = CompletableDeferred<Unit>()
            result = secretAfter(gate)
            run(isOneForm = true) {
                await().enter("address", "http://home")
                await().form.onSave()
                val saving = await { finished.isNotEmpty() && !it.canClose }
                saving.onClose()
                saving.form.onDismiss()
                closed shouldBe 0
                gate.complete(Unit)
                await { it.end != null }.end?.secret shouldBe "s3cret"
            }
            late.shouldBeEmpty()
        }

        test("steps that failed can be closed again") {
            result = { StepsResult.Failed(StepProblem("There was no answer.")) }
            run(isOneForm = true) {
                await().enter("address", "http://home")
                await().form.onSave()
                await { it.problem != null && it.canClose && !it.form.isBusy }.onClose()
            }
            closed shouldBe 1
        }

        test("leaving the page tells that nobody saw the secret") {
            val gate = CompletableDeferred<Unit>()
            result = secretAfter(gate)
            run(isOneForm = true) {
                await().enter("address", "http://home")
                await().form.onSave()
                await { finished.isNotEmpty() && !it.canClose }
                isOpen = false
                awaitModel<String>()
                gate.complete(Unit)
                withTimeout(1.minutes) { while (late.isEmpty()) delay(10) }
            }
            late shouldBe listOf("Nobody saw the secret.")
        }
    })
