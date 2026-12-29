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

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.client.api.SettingsAnswer
import anystream.client.api.SettingsApiClient
import anystream.models.api.NumberStyle
import anystream.models.api.SettingChange
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingRejection
import anystream.models.api.SettingValue
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val SAVED = "Saved"
private const val UNDONE = "Undone"
private const val SAVED_FOR_RESTART = "Saved. Applies after a restart of the server."

/** What was entered for a setting and isn't saved yet, or what was wrong with it. */
internal class SettingDraft(
    /** Null when the saved value is shown again. */
    val input: SettingInput?,
    /** The value that was changed. */
    val seen: SettingValue?,
    val error: String? = null,
    val isSaving: Boolean = false,
    /** What is being saved. */
    val change: SettingChange? = null,
)

/** The value that the server answered with, which it is before all values are loaded again. */
private class AnsweredValue(
    /** The versions before it. Several changes in a row were all made on the first of them. */
    val replaced: Set<String>,
    val value: SettingValue,
    /** Somebody else changed it when this is false. */
    val isOwn: Boolean,
)

/** Everything that changes settings. What was entered is only here and never stored. */
@Stable
internal class SettingsEditor(
    private val settings: SettingsApiClient,
    private val scope: CoroutineScope,
) {
    var numbers: NumberStyle = NumberStyle.English

    private val drafts = mutableStateMapOf<String, SettingDraft>()

    /** One after the other, so that the last change wins. */
    private val saving = Mutex()
    private val answered = mutableStateMapOf<String, AnsweredValue>()

    /** The one that is open. */
    var form: SettingForm? by mutableStateOf(null)
        private set
    var feedback: SettingFeedback? by mutableStateOf(null)
        private set

    /** Nothing may move or disappear below the hands of the user. */
    val isEditing: Boolean get() = form != null || drafts.values.any { it.input != null }

    /** With what is newer than the [values]. */
    fun update(values: Map<String, SettingValue>): Map<String, SettingValue> =
        if (answered.isEmpty()) {
            values
        } else {
            values.mapValues { (id, value) -> answered[id]?.takeIf { value.version in it.replaced }?.value ?: value }
        }

    /** What the user saved after the [version]. */
    private fun findOwnAnswer(
        id: String,
        version: String?,
    ): SettingValue? = answered[id]?.takeIf { it.isOwn && version in it.replaced }?.value

    fun findDraft(id: String): SettingDraft? = drafts[id]

    fun edit(
        setting: KnownSetting,
        input: SettingInput,
    ) {
        val id = setting.field.id
        drafts[id] = SettingDraft(input, seenBy(setting))
    }

    fun cancel(id: String) {
        if (drafts[id]?.isSaving != true) drafts.remove(id)
    }

    /** What was shown when the user started, as others can change it meanwhile. */
    private fun seenBy(setting: KnownSetting): SettingValue? {
        val draft = drafts[setting.field.id]
        if (draft?.input != null) return draft.seen
        return setting.value?.let { findOwnAnswer(setting.field.id, it.version) ?: it }
    }

    fun save(
        setting: KnownSetting,
        input: SettingInput,
    ) {
        val field = setting.field
        val seen = seenBy(setting)
        val change = field.toChange(input, seen, numbers).getOrElse {
            drafts[field.id] = SettingDraft(input, seen, error = it.message)
            return
        }
        val current = drafts[field.id]?.takeIf { it.isSaving }
        if (change == null && current == null) {
            drafts.remove(field.id)
            return
        }
        val next = change ?: SettingChange(field.id, seen?.value, seen?.values)
        // Enter saves, and then leaving the field does.
        if (next != current?.change) send(setting, input, next, seen)
    }

    private fun send(
        setting: KnownSetting,
        input: SettingInput?,
        change: SettingChange,
        seen: SettingValue?,
        isUndo: Boolean = false,
    ) {
        val field = setting.field
        val draft = SettingDraft(input, seen, isSaving = true, change = change)
        drafts[field.id] = draft
        scope.startToFinish {
            saving.withLock {
                val failure = trySaving(setting, change, seen, isUndo)
                // Something newer was entered meanwhile.
                if (drafts[field.id] !== draft) return@withLock
                if (failure == null) {
                    drafts.remove(field.id)
                } else {
                    drafts[field.id] = SettingDraft(input.takeIf { failure.canCorrect && field.isTyped(input) }, seen, failure.text)
                }
            }
        }
    }

    private class Failure(
        val text: String,
        /** Not when somebody else changed it, whose value is shown then. */
        val canCorrect: Boolean = true,
    )

    /** @return null when it was saved. */
    private suspend fun trySaving(
        setting: KnownSetting,
        change: SettingChange,
        seen: SettingValue?,
        isUndo: Boolean,
    ): Failure? {
        val id = setting.field.id
        val before = findOwnAnswer(id, seen?.version) ?: seen
        val saved = try {
            if (setting.slot != null) {
                setting.slot.onSave(change)
                null
            } else {
                when (val answer = settings.save(listOf(change.copy(version = before?.version)))) {
                    is SettingsAnswer.Refused -> {
                        val problem = answer.rejection.problems
                            .firstOrNull()
                            ?.text ?: SAVE_FAILED
                        val present = answer.rejection.values[id]
                        if (present != null) remember(id, before?.version, present, isOwn = false)
                        return Failure(problem, canCorrect = present == null)
                    }

                    is SettingsAnswer.Done -> {
                        answer.result[id]?.also { remember(id, before?.version, it, isOwn = true) }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: NotConfirmed) {
            return null
        } catch (e: Throwable) {
            return Failure(e.toSaveProblem())
        }
        val isSecret = setting.field.type == SettingFieldType.SECRET
        val isSame = saved != null && saved.all == before?.all
        val undo: (() -> Unit)? = if (isUndo || isSecret || isSame || before == null) {
            null
        } else {
            { send(setting, null, SettingChange(id, before.value, before.values), saved, isUndo = true) }
        }
        val text = when {
            isUndo -> UNDONE
            setting.field.needsRestart -> SAVED_FOR_RESTART
            else -> SAVED
        }
        tell(text, undo)
        return null
    }

    private fun remember(
        id: String,
        replaced: String?,
        value: SettingValue,
        isOwn: Boolean,
    ) {
        answered[id] = AnsweredValue(answered[id]?.replaced.orEmpty() + listOfNotNull(replaced) - value.version, value, isOwn)
    }

    fun tell(
        text: String,
        onUndo: (() -> Unit)? = null,
        isError: Boolean = false,
    ) {
        lateinit var next: SettingFeedback

        fun hide() {
            if (feedback === next) feedback = null
        }
        val undo = onUndo?.let {
            {
                hide()
                it()
            }
        }
        next = SettingFeedback(text, undo, isError, ::hide)
        feedback = next
    }

    fun run(field: SettingField) {
        val action = field.action ?: return
        if (drafts[field.id]?.isSaving == true) return
        drafts[field.id] = SettingDraft(null, null, isSaving = true)
        scope.startToFinish {
            val error = try {
                when (val answer = settings.runAction(action)) {
                    is SettingsAnswer.Refused -> {
                        answer.rejection.problems
                            .firstOrNull()
                            ?.text ?: RUN_FAILED
                    }

                    is SettingsAnswer.Done -> {
                        answer.result.text.takeUnless { answer.result.isSuccessful } ?: null.also { tell(answer.result.text) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                e.toProblem(RUN_FAILED)
            }
            if (error == null) drafts.remove(field.id) else drafts[field.id] = SettingDraft(null, null, error)
        }
    }

    fun openForm(id: String) {
        form?.close()
        lateinit var opened: SettingForm
        opened = SettingForm(id, scope) { if (form === opened) form = null }
        form = opened
    }

    /** @return why nothing was saved, null when everything was. */
    suspend fun saveTogether(
        changes: List<SettingChange>,
        needsRestart: Boolean,
    ): SettingRejection? {
        val answer = saving.withLock {
            // The same form can have been saved before.
            val latest = changes.map { it.copy(version = findOwnAnswer(it.id, it.version)?.version ?: it.version) }
            settings.save(latest).also { answer ->
                if (answer !is SettingsAnswer.Done) return@also
                latest.forEach { change -> answer.result[change.id]?.let { remember(change.id, change.version, it, isOwn = true) } }
            }
        }
        if (answer is SettingsAnswer.Refused) return answer.rejection
        tell(if (needsRestart) SAVED_FOR_RESTART else SAVED)
        return null
    }
}

/** Also finishes when the user leaves the page right after it. */
internal fun CoroutineScope.startToFinish(action: suspend () -> Unit) {
    launch(start = CoroutineStart.UNDISPATCHED) { withContext(NonCancellable) { action() } }
}

internal const val SAVE_FAILED = "Couldn't save. Try again."
private const val RUN_FAILED = "That didn't work. Try again."

/** What was typed can be corrected. A switch or choice just shows the saved value again. */
private fun SettingField.isTyped(input: SettingInput?): Boolean =
    when (type) {
        SettingFieldType.SWITCH, SettingFieldType.CHOICE -> false
        SettingFieldType.NUMBER, SettingFieldType.DURATION -> input is SettingInput.Amounts
        else -> input != SettingInput.Default
    }

private fun Throwable.toSaveProblem(): String = toProblem(SAVE_FAILED)

internal fun Throwable.toProblem(failure: String): String {
    val error = this as? AnyStreamClientException ?: return failure
    val status = error.response?.status ?: return "Can't reach the server. Check your connection."
    return if (status == HttpStatusCode.Forbidden) "You don't have permission to change this." else failure
}
