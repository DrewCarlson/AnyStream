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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.api.SettingsAnswer
import anystream.client.findNumberStyle
import anystream.models.api.NumberStyle
import anystream.models.api.SettingActionResult
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import anystream.models.api.textOf
import anystream.presentation.core.Presenter
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope

private const val TEST_FAILED = "Couldn't run the test. Try again."

/** A form for something that the server doesn't describe, for example a user, with the same rows and checks as the settings. */
data class SettingFormProps(
    /** What was entered is forgotten when it is another one. */
    val id: String,
    val title: String,
    val help: String? = null,
    val fields: List<FormField>,
    /** Fields without one have their default. */
    val values: Map<String, SettingValue> = emptyMap(),
    /** Saves even when nothing was changed. */
    val isNew: Boolean = false,
    /** Gets what was changed. The answer is what is wrong with it, null when it was saved. Goes on when the form is left. */
    val onSave: suspend (List<SettingChange>) -> SettingRejection?,
    val onTest: (suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>)? = null,
    /** After it was saved, or left. */
    val onClose: () -> Unit,
    val numbers: NumberStyle = findNumberStyle(),
    /** Of the button for [onSave], like "Test and save". */
    val mainText: String = "Save",
    /** Saves without what [onSave] tests first. Is offered after [onSave] had an objection. */
    val onSaveAnyway: (suspend (List<SettingChange>) -> SettingRejection?)? = null,
    /** Gets why it wasn't saved when the user has left the form meanwhile. */
    val onLateProblem: (String) -> Unit = {},
)

/** One form that is open. */
@SingleIn(AppScope::class)
@Inject
class SettingFormPresenter : Presenter<SettingFormProps, SettingFormModel> {
    @Composable
    override fun model(props: SettingFormProps): SettingFormModel = key(props.id) { produceModel(props) }

    @Composable
    private fun produceModel(props: SettingFormProps): SettingFormModel {
        val scope = rememberCoroutineScope()
        val onClose by rememberUpdatedState(props.onClose)
        val form = remember { SettingForm(props.id, scope) { onClose() } }
        DisposableEffect(form) { onDispose(form::abandon) }
        return form.model(
            title = props.title,
            help = props.help,
            fields = props.fields.map { it.field },
            known = props.fields.withValues(props.values, props.numbers),
            numbers = props.numbers,
            canChange = true,
            isNew = props.isNew,
            onSave = props.onSave,
            onTest = props.onTest,
            onLateProblem = props.onLateProblem,
            mainText = props.mainText,
            onSaveAnyway = props.onSaveAnyway,
        )
    }
}

/** What nobody has saved yet has its default. */
internal fun List<FormField>.withValues(
    values: Map<String, SettingValue>,
    numbers: NumberStyle,
) = KnownSettings(this, associate { it.field.id to (values[it.field.id] ?: it.field.defaultValue(numbers)) })

private fun SettingField.defaultValue(numbers: NumberStyle): SettingValue {
    if (type == SettingFieldType.SECRET) return SettingValue(hasValue = false, text = "Not set", version = "")
    val values = defaults ?: listOfNotNull(default)
    return SettingValue(default, defaults, text = textOf(values, numbers = numbers), version = "")
}

/** What was entered in a form that is saved as a whole. Each time that one is opened it is another object. */
@Stable
internal class SettingForm(
    val id: String,
    private val scope: CoroutineScope,
    private val onClose: () -> Unit,
) {
    private val drafts = mutableStateMapOf<String, SettingDraft>()
    var testResult: SettingActionResult? by mutableStateOf(null)
        private set

    /** Whether something was wrong that isn't checked by the client. */
    private var hasObjection by mutableStateOf(false)

    var isBusy by mutableStateOf(false)
        private set
    var error: String? by mutableStateOf(null)
        private set
    var errorCount by mutableIntStateOf(0)
        private set

    /** Another one after each change. */
    var revision by mutableIntStateOf(0)
        private set

    /** Answers can still arrive, but there is nowhere to show them. */
    var isClosed = false
        private set

    fun close() {
        if (isClosed) return
        abandon()
        onClose()
    }

    /** Like [close] when nobody has to know. */
    fun abandon() {
        isClosed = true
        drafts.clear()
    }

    /** @param onLateProblem gets why it wasn't saved when the user has left the form meanwhile. */
    fun model(
        title: String,
        help: String?,
        fields: List<SettingField>,
        known: KnownSettings,
        numbers: NumberStyle,
        canChange: Boolean,
        isNew: Boolean = false,
        onSave: suspend (List<SettingChange>) -> SettingRejection?,
        onTest: (suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>)?,
        onLateProblem: (String) -> Unit = {},
        mainText: String = "Save",
        onSaveAnyway: (suspend (List<SettingChange>) -> SettingRejection?)? = null,
    ): SettingFormModel {
        val settings = findShown(fields, known, numbers)

        fun save(action: suspend (List<SettingChange>) -> SettingRejection?) = save(settings, known, numbers, isNew, action, onLateProblem)
        return SettingFormModel(
            id = id,
            title = title,
            help = help,
            rows = rows(settings, numbers, canChange),
            isBusy = isBusy,
            hasChanges = hasChanges(known, numbers),
            error = error,
            testResult = testResult,
            onSave = { save(onSave) },
            onTest = onTest?.let { { test(settings, known, numbers, it) } },
            onDismiss = ::close,
            errorCount = errorCount,
            mainText = mainText,
            onSaveAnyway = onSaveAnyway?.takeIf { hasObjection }?.let { { save(it) } },
            hasHiddenRows = settings.size < fields.size,
        )
    }

    /** Choosing what is saved already is no change. */
    fun hasChanges(
        known: KnownSettings,
        numbers: NumberStyle,
    ): Boolean =
        drafts.any { (id, draft) ->
            draft.input != null && known.find(id)?.let { findChange(it, draft, numbers) } != Result.success(null)
        }

    /** Those of [fields] that are shown with the present answers, which can be to any of the [known] ones. */
    fun findShown(
        fields: List<SettingField>,
        known: KnownSettings,
        numbers: NumberStyle,
    ): List<KnownSetting> {
        val all by lazy { findValues(known, numbers).trimmed() }
        val shown = fields.filter { field ->
            field.shownIf.isMet { id ->
                when (val input = drafts[id]?.input) {
                    is SettingInput.Values -> input.values
                    SettingInput.Default -> known.find(id)?.field?.let { it.defaults ?: it.default?.let(::listOf) }
                    else -> known.findValues(id)
                }
            }
        }
        return shown.map(known::find).filter { it.form?.isShown?.invoke(all) != false }
    }

    fun rows(
        settings: List<KnownSetting>,
        numbers: NumberStyle,
        canChange: Boolean = true,
    ): List<SettingRow> =
        settings.map { setting ->
            val onEdit = { input: SettingInput -> edit(setting, input) }
            settingRow(
                setting = setting,
                draft = drafts[setting.field.id],
                numbers = numbers,
                canChange = canChange,
                onEdit = onEdit,
                onSave = onEdit,
                onCancel = { cancel(setting.field.id) },
                onRemember = { rememberDraft(setting.field.id) },
            )
        }

    /** What is in all fields of the client, without secrets that are saved. */
    fun findValues(
        known: KnownSettings,
        numbers: NumberStyle,
    ): FormValues {
        val values = known.ids.mapNotNull(known::find).mapNotNull { setting ->
            setting.field.presentValues(drafts[setting.field.id]?.input, setting.value, numbers)?.let { setting.field.id to it }
        }
        return FormValues(values.toMap(), drafts.filterValues { it.input != null }.keys)
    }

    private fun edit(
        setting: KnownSetting,
        input: SettingInput,
    ) {
        if (isBusy || isClosed) return
        val id = setting.field.id
        drafts[id] = SettingDraft(input, drafts[id]?.seen ?: setting.value)
        forgetAnswers()
    }

    private fun cancel(id: String) {
        if (isBusy || isClosed) return
        drafts.remove(id)
        forgetAnswers()
    }

    private fun rememberDraft(id: String): () -> Unit {
        val former = drafts[id]
        return {
            if (!isBusy && !isClosed && drafts[id] !== former) {
                if (former == null) drafts.remove(id) else drafts[id] = former
                forgetAnswers()
            }
        }
    }

    private fun forgetAnswers() {
        testResult = null
        error = null
        hasObjection = false
        revision += 1
    }

    /** Null when some of the [settings] are wrong, which is shown then. */
    fun findChanges(
        settings: List<KnownSetting>,
        known: KnownSettings,
        numbers: NumberStyle,
    ): List<SettingChange>? {
        val isChecked = settings.any { it.form != null }
        val all = if (isChecked) findValues(known, numbers).trimmed() else emptyMap()
        val errors = mutableMapOf<String, String>()
        val changes = settings.mapNotNull { setting ->
            val field = setting.field
            val draft = drafts[field.id]
            val change = findChange(setting, draft, numbers).getOrElse {
                errors[field.id] = it.message ?: SAVE_FAILED
                null
            }
            if (field.id !in errors) setting.form?.findProblem(all[field.id], all)?.let { errors[field.id] = it }
            change
        }
        settings.forEach { setting ->
            val draft = drafts[setting.field.id]
            val problem = errors[setting.field.id]
            // What was wrong at the last try can be right now.
            if (draft?.error != problem) drafts[setting.field.id] = SettingDraft(draft?.input, draft?.seen ?: setting.value, problem)
        }
        if (errors.isNotEmpty()) errorCount += 1
        return changes.takeIf { errors.isEmpty() }
    }

    private fun findChange(
        setting: KnownSetting,
        draft: SettingDraft?,
        numbers: NumberStyle,
    ): Result<SettingChange?> {
        val input = draft?.input ?: return Result.success(null)
        // An empty field leaves the saved secret as it is.
        val isUntouched = setting.field.type == SettingFieldType.SECRET &&
            (input as? SettingInput.Values)?.values?.all { it.isBlank() } == true
        if (isUntouched) return Result.success(null)
        val change = setting.field.toChange(input, draft.seen, numbers)
        val entered = (input as? SettingInput.Values)?.values?.singleOrNull()
        return if (setting.form?.keepsSpaces == true && entered != null) change.map { it?.copy(value = entered) } else change
    }

    private fun save(
        settings: List<KnownSetting>,
        known: KnownSettings,
        numbers: NumberStyle,
        isNew: Boolean,
        onSave: suspend (List<SettingChange>) -> SettingRejection?,
        onLateProblem: (String) -> Unit,
    ) {
        if (isBusy || isClosed) return
        val changes = findChanges(settings, known, numbers) ?: return
        if (changes.isEmpty() && !isNew) return close()
        run(SAVE_FAILED, onLateProblem) {
            val rejection = onSave(changes)
            when {
                rejection == null -> close()
                isClosed -> onLateProblem(rejection.problems.firstOrNull()?.text ?: SAVE_FAILED)
                else -> showProblems(rejection, settings)
            }
        }
    }

    fun test(
        settings: List<KnownSetting>,
        known: KnownSettings,
        numbers: NumberStyle,
        onTest: suspend (List<SettingChange>) -> SettingsAnswer<SettingActionResult>,
    ) {
        if (isBusy || isClosed) return
        val changes = findChanges(settings, known, numbers) ?: return
        testResult = null
        run(TEST_FAILED) {
            val answer = onTest(changes.map { it.copy(version = null) })
            if (isClosed) return@run
            when (answer) {
                is SettingsAnswer.Refused -> showProblems(answer.rejection, settings)
                is SettingsAnswer.Done -> testResult = answer.result
            }
        }
    }

    /** At their fields, and those of others at the end of the form. */
    fun showProblems(
        rejection: SettingRejection,
        settings: List<KnownSetting>,
    ) {
        hasObjection = true
        errorCount += 1
        if (rejection.problems.isEmpty()) error = SAVE_FAILED
        rejection.problems.forEach { problem ->
            val setting = settings.find { it.field.id == problem.id }
            if (setting == null) {
                error = problem.text
            } else {
                val draft = drafts[problem.id]
                // The next try replaces the value of somebody else, which the user knows about then.
                val seen = rejection.values[problem.id] ?: draft?.seen ?: setting.value
                drafts[problem.id] = SettingDraft(draft?.input, seen, problem.text)
            }
        }
    }

    fun hasError(id: String): Boolean = drafts[id]?.error != null

    /** Goes on when the form is left, but nothing can be entered meanwhile. */
    fun run(
        failure: String,
        onLateProblem: (String) -> Unit = {},
        action: suspend () -> Unit,
    ) {
        isBusy = true
        error = null
        scope.startToFinish {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                val problem = e.toProblem(failure)
                if (isClosed) onLateProblem(problem) else error = problem
            } finally {
                isBusy = false
            }
        }
    }
}

private fun FormValues.trimmed(): Map<String, List<String>> = all.mapValues { (_, values) -> values.map(String::trim) }

/** @param values null for a secret that is saved. */
private fun FormField.findProblem(
    values: List<String>?,
    all: Map<String, List<String>>,
): String? {
    if (values == null) return null
    return when {
        isRequired && values.all(String::isEmpty) -> requiredText
        maxLength != null && values.any { it.length > maxLength } -> "Enter at most $maxLength characters."
        else -> check(values.firstOrNull().orEmpty(), all)
    }
}
