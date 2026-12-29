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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.api.SettingsAnswer
import anystream.client.findNumberStyle
import anystream.models.api.NumberStyle
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingValue
import anystream.presentation.core.Presenter
import anystream.presentation.settings.pages.FormField
import anystream.presentation.settings.pages.FormValues
import anystream.presentation.settings.pages.KnownSetting
import anystream.presentation.settings.pages.KnownSettings
import anystream.presentation.settings.pages.SAVE_FAILED
import anystream.presentation.settings.pages.SettingForm
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.withValues
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope

private const val STEP_FAILED = "That didn't work. Try again."

/** Answers can lead to steps with other answers, but not endlessly. */
private const val MAX_ROUNDS = 5

data class StepsProps(
    /** What was entered is forgotten when it is another one. */
    val id: String,
    val title: String,
    /** The steps for the answers so far. The first one is always the same. */
    val steps: (FormValues) -> List<FormStep>,
    /** What is in the fields at first. Others have their default. */
    val values: Map<String, SettingValue> = emptyMap(),
    /** Of the main button in the last step, like "Add webhook". */
    val finish: String,
    /** Gets the changed fields of all steps, see [FormValues] for the others. Goes on when the steps are closed. */
    val onFinish: suspend (List<SettingChange>) -> StepsResult,
    /** After it was done or left. */
    val onClose: () -> Unit,
    val isOneForm: Boolean = false,
    /** Tries what was entered without making it, for a form with all fields. In steps [FormStep.onNext] does that. */
    val onTest: (suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>)? = null,
    /** Gets why it failed when the user has closed the steps meanwhile. */
    val onLateProblem: (String) -> Unit = {},
    val numbers: NumberStyle = findNumberStyle(),
)

/** Makes something new in one or several steps. Everything stays in the fields until the end. */
@SingleIn(AppScope::class)
@Inject
class StepsPresenter : Presenter<StepsProps, StepsModel> {
    @Composable
    override fun model(props: StepsProps): StepsModel =
        key(props.id) {
            val scope = rememberCoroutineScope()
            val steps = remember { OpenSteps(props, scope) }
            steps.props = props
            DisposableEffect(steps) { onDispose(steps.form::abandon) }
            steps.model()
        }
}

/** The steps that the present answers need, and what is in them. */
private class PresentSteps(
    val steps: List<FormStep>,
    val known: KnownSettings,
)

@Stable
private class OpenSteps(
    var props: StepsProps,
    scope: CoroutineScope,
) {
    val form = SettingForm(props.id, scope) { props.onClose() }
    private var index by mutableIntStateOf(0)
    private var end: StepsEnd? by mutableStateOf(null)

    /** Its answer can have a secret that nobody can see later. */
    private var isFinishing by mutableStateOf(false)

    /** With the [SettingForm.revision] that it is about, as every change can solve it. */
    private var failure: Pair<Int, StepProblem>? by mutableStateOf(null)

    private fun findSteps(): PresentSteps {
        fun List<FormStep>.known() = flatMap { it.fields }.withValues(props.values, props.numbers)
        var steps = props.steps(FormValues(emptyMap(), emptySet()))
        repeat(MAX_ROUNDS) {
            val known = steps.known()
            val next = props.steps(form.findValues(known, props.numbers))
            val isSame = next.map { it.id } == steps.map { it.id }
            steps = next
            if (isSame) return PresentSteps(steps.arranged(), steps.known())
        }
        return PresentSteps(steps.arranged(), steps.known())
    }

    private fun List<FormStep>.arranged(): List<FormStep> =
        if (!props.isOneForm || size < 2) {
            this
        } else {
            val steps = this
            val merged = FormStep(
                id = first().id,
                title = props.title,
                fields = flatMap { it.fields },
                finish = last().finish,
                onNext = { changes -> steps.firstNotNullOfOrNull { it.onNext?.invoke(changes) } },
            )
            listOf(merged)
        }

    fun model(): StepsModel {
        val present = findSteps()
        val steps = present.steps
        val index = index.coerceAtMost(steps.lastIndex)
        val step = steps[index]
        val settings = present.shownIn(step)
        val problem = failure?.takeIf { it.first == form.revision }?.second
        val mainText = if (index == steps.lastIndex) step.finish ?: props.finish else step.next
        return StepsModel(
            title = props.title,
            index = index,
            count = steps.size,
            form = SettingFormModel(
                id = form.id,
                title = step.title,
                help = step.help,
                rows = form.rows(settings, props.numbers),
                isBusy = form.isBusy,
                hasChanges = form.hasChanges(present.known, props.numbers),
                error = form.error,
                testResult = form.testResult,
                onSave = ::goOn,
                onTest = props.onTest?.takeIf { props.isOneForm }?.let { { test(settings, present.known, it) } },
                onDismiss = ::close,
                errorCount = form.errorCount,
                mainText = mainText,
            ),
            mainText = mainText,
            problem = problem,
            onSolve = problem?.backTo?.let { id -> { goTo { it.id == id } } },
            onSkip = if (problem?.skipText == null) null else ({ goOn(isSkipping = true) }),
            isSingleChoice = index < steps.lastIndex && settings.singleOrNull()?.field?.type == SettingFieldType.CHOICE,
            onBack = if (index == 0) null else ({ goBack(index) }),
            onClose = ::close,
            canClose = !isFinishing,
            end = end,
        )
    }

    private fun test(
        settings: List<KnownSetting>,
        known: KnownSettings,
        onTest: suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>,
    ) {
        if (end == null) form.test(settings, known, props.numbers, onTest)
    }

    private fun PresentSteps.shownIn(step: FormStep): List<KnownSetting> = form.findShown(step.fields.map(FormField::field), known)

    private fun close() {
        // What was made is there, and the secret would be lost.
        if (end == null && !isFinishing) form.close()
    }

    private fun goBack(from: Int) {
        if (form.isBusy || end != null) return
        failure = null
        index = from - 1
    }

    private fun goTo(isWanted: (FormStep) -> Boolean) {
        if (form.isBusy) return
        val found = findSteps().steps.indexOfFirst(isWanted)
        if (found < 0) return
        failure = null
        index = found
    }

    private fun goOn() = goOn(isSkipping = false)

    /** Looks at the answers again, as this can follow a choice at once. */
    private fun goOn(isSkipping: Boolean) {
        if (form.isBusy || form.isClosed || end != null) return
        val present = findSteps()
        val steps = present.steps
        val index = index.coerceAtMost(steps.lastIndex)
        val step = steps[index]
        form.findChanges(present.shownIn(step), present.known, props.numbers) ?: return
        val entered = steps.take(index + 1).flatMap { present.shownIn(it) }
        // An answer of this step can make an earlier one wrong.
        val changes = form.findChanges(entered, present.known, props.numbers) ?: return showFirstError(present)
        val test = step.onNext.takeUnless { isSkipping }
        val isLast = index == steps.lastIndex
        failure = null
        if (!isLast && test == null) {
            this.index = index + 1
            return
        }
        isFinishing = isLast && test == null
        form.run(if (isLast) SAVE_FAILED else STEP_FAILED, props.onLateProblem) {
            try {
                val problem = test?.invoke(changes)
                when {
                    problem != null -> {
                        fail(problem)
                    }

                    isLast -> {
                        isFinishing = true
                        finish(changes, present, entered)
                    }

                    !form.isClosed -> {
                        this.index = index + 1
                    }
                }
            } finally {
                isFinishing = false
            }
        }
    }

    private fun fail(problem: StepProblem) {
        if (form.isClosed) props.onLateProblem(problem.text) else failure = form.revision to problem
    }

    private suspend fun finish(
        changes: List<SettingChange>,
        present: PresentSteps,
        entered: List<KnownSetting>,
    ) {
        when (val result = props.onFinish(changes)) {
            is StepsResult.Done -> {
                val last = result.end
                if (last == null) {
                    form.close()
                } else if (form.isClosed) {
                    // The page was left meanwhile.
                    last.lostText?.let(props.onLateProblem)
                } else {
                    end = last.copy {
                        last.onDone()
                        form.close()
                    }
                }
            }

            StepsResult.Continue -> {
                Unit
            }

            is StepsResult.Refused -> {
                if (form.isClosed) {
                    val problem = result.rejection.problems.firstOrNull()
                    props.onLateProblem(problem?.text ?: SAVE_FAILED)
                } else {
                    form.showProblems(result.rejection, entered)
                    showFirstError(present)
                }
            }

            is StepsResult.Failed -> {
                fail(result.problem)
            }
        }
    }

    private fun showFirstError(present: PresentSteps) {
        val found = present.steps.indexOfFirst { step -> present.shownIn(step).any { form.hasError(it.field.id) } }
        if (found >= 0) index = found
    }
}

private fun StepsEnd.copy(onDone: () -> Unit) = StepsEnd(title, text, secret, link, hasQr, lostText, onDone)
