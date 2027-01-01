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

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentType
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.models.api.SettingActionResult
import anystream.presentation.settings.pages.FieldKind
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.ui.components.Skeleton
import anystream.ui.components.SkeletonBox
import anystream.ui.settings.pages.NEEDS_RESTART
import anystream.ui.settings.pages.UNKNOWN_TYPE
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.ComposePlatform
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.composePlatform
import anystream.util.ignoreFailure

/** Longer lists would push the other fields out of sight. */
private const val MOST_OPTIONS_IN_PLACE = 3
private const val MOST_CHECKS_IN_PLACE = 6

/** What is told in a form because it can do harm, by its id. */
private val WARNINGS = setOf("not-encrypted")

/** Whether pressing an option is all there is to do, so that it needs no button. */
internal val SettingFormModel.savesAtOnce: Boolean
    get() = rows
        .singleOrNull()
        ?.takeIf { it.isEnabled && !hasHiddenRows }
        ?.control
        .let { it is SettingControl.Choice || it is SettingControl.Color }

/** Whether it needs only a part of a phone. */
internal val SettingFormModel.isLow: Boolean get() = savesAtOnce

/** Going through folders changes nothing until one is used. */
private val SettingFormModel.isFolder: Boolean get() = rows.singleOrNull()?.control is SettingControl.Folder

/** A form in its own [FormFrame]. */
@Composable
internal fun FormSheet(
    form: SettingFormModel,
    modifier: Modifier = Modifier,
) {
    val savesAtOnce = form.savesAtOnce
    FormFrame(
        title = form.title,
        mainText = when {
            savesAtOnce -> null
            form.isFolder && form.mainText == "Save" -> USE_FOLDER
            else -> form.mainText
        },
        onMain = form.onSave,
        onClose = form.onDismiss,
        // With a single choice there is only something to keep after it couldn't be saved.
        hasChanges = form.hasChanges && !savesAtOnce && !form.isFolder,
        isBusy = form.isBusy,
        modifier = modifier,
        isLow = form.isLow,
        second = form.onSaveAnyway?.let { FormAction("Save anyway", it) },
        answer = form.answer,
    ) {
        FormFields(form, hasLabel = form.rows.singleOrNull()?.title != form.title, onChoose = form.onSave.takeIf { savesAtOnce })
    }
}

private const val USE_FOLDER = "Use this folder"

/**
 * All fields of a form, for the inside of a [FormFrame]. Large ones open in its place.
 *
 * @param hasLabel whether the only field has one. The title above it often tells the same.
 * @param onChoose after an option of the only field was pressed.
 */
@Composable
internal fun FormFields(
    form: SettingFormModel,
    modifier: Modifier = Modifier,
    hasLabel: Boolean = false,
    onChoose: (() -> Unit)? = null,
) {
    val frame = LocalFormFrame.current
    FocusWrongField(form)
    val isAlone = form.rows.size == 1
    TypeAtOnce(form)
    val open = frame?.openRow
    val openIndex = form.rows.indexOfFirst { it.id == open || (open != null && isHourList(open, it.id)) }
    if (open != null && openIndex >= 0) {
        val row = form.rows[openIndex]
        CompositionLocalProvider(LocalFormRow provides FormRowPlace(row.id, openIndex)) {
            OpenField(open, row, modifier)
        }
        return
    }
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(fieldSpace)) {
        form.help?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
        val lastTyped = form.rows.indexOfLast { it.isEnabled && it.isTyped }
        form.rows.forEachIndexed { index, row ->
            key(row.id) {
                CompositionLocalProvider(LocalFormRow provides FormRowPlace(row.id, index)) {
                    FormRow(
                        row = row,
                        isAlone = isAlone,
                        // Also when other fields come after it.
                        hasLabel = if (isAlone) hasLabel else row.title != form.title,
                        end = FieldEnd(hasNext = index < lastTyped, onDone = { if (!form.isBusy) form.onSave() }),
                        onChoose = onChoose.takeIf { isAlone },
                    )
                }
            }
        }
        form.onTest?.let { FormButton("Test", it, Modifier.takesFormFocus(), isEnabled = !form.isBusy) }
    }
}

/** After each try to save, also for those who use a finger. */
@Composable
private fun FocusWrongField(form: SettingFormModel) {
    val frame = LocalFormFrame.current ?: return
    val seen = remember(form.id) {
        // Another step can lead back to one with a wrong field.
        if (form.errorCount > 0) frame.focus.next = form.firstError
        mutableIntStateOf(form.errorCount)
    }
    LaunchedEffect(form.id, form.errorCount) {
        if (form.errorCount == seen.intValue) return@LaunchedEffect
        seen.intValue = form.errorCount
        val wrong = form.firstError ?: return@LaunchedEffect
        // While its own field is open, the error is shown there.
        if (frame.openRow != null && frame.openRow != wrong) frame.close()
        frame.focus.request(wrong, isForced = true)
    }
}

/** Opens the keyboard of a phone where the first thing to do is typing. */
@Composable
private fun TypeAtOnce(form: SettingFormModel) {
    val frame = LocalFormFrame.current ?: return
    if (composePlatform == ComposePlatform.DESKTOP || LocalKeyFocus.current.isTelevision) return
    LaunchedEffect(form.id) {
        val first = form.rows.firstOrNull()?.takeIf { it.isEnabled } ?: return@LaunchedEffect
        val isWritten = when (val control = first.control) {
            is SettingControl.Text -> form.rows.size == 1 || control.text.isEmpty()
            is SettingControl.Secret -> !control.isSaved && control.entered.isEmpty()
            else -> false
        }
        if (isWritten && form.errorCount == 0 && frame.focus.next == null) frame.focus.request(first.id, isForced = true)
    }
}

private val SettingRow.isTyped: Boolean
    get() = when (val control = control) {
        is SettingControl.Text, is SettingControl.Entries -> true
        is SettingControl.Secret -> !control.isSaved || control.entered.isNotEmpty()
        is SettingControl.Number -> control.amount != null
        else -> false
    }

/** Whether only its value is shown, with everything else after a press. */
@Composable
private fun SettingRow.opens(): Boolean {
    val isTelevision = LocalKeyFocus.current.isTelevision
    return when (val control = control) {
        is SettingControl.Choice -> control.options.size > MOST_OPTIONS_IN_PLACE
        is SettingControl.Choices -> control.options.size > MOST_CHECKS_IN_PLACE
        is SettingControl.Number -> control.choices.isNotEmpty()
        is SettingControl.Folder, is SettingControl.FileName -> true
        is SettingControl.Text, is SettingControl.Secret, is SettingControl.Entries -> isTelevision
        else -> false
    }
}

@Composable
private fun FormRow(
    row: SettingRow,
    isAlone: Boolean,
    hasLabel: Boolean,
    end: FieldEnd,
    onChoose: (() -> Unit)?,
) {
    val frame = LocalFormFrame.current
    val isTelevision = LocalKeyFocus.current.isTelevision
    val isPicked = !isAlone && frame != null && row.isEnabled && row.opens()
    Column(Modifier.fillMaxWidth()) {
        when {
            row.id in WARNINGS -> {
                FieldWarning(row.title, row.text ?: (row.control as? SettingControl.Info)?.text.orEmpty())
            }

            !row.isEnabled || row.control == null -> {
                FixedValue(row)
            }

            isPicked -> {
                PickRow(row.title, row.presentText, onOpen = { frame.open(row.id) })
                row.help?.let { FieldHelp(it) }
                row.error?.let { FieldError(it) }
            }

            else -> {
                // Screen readers get it with the field.
                if (hasLabel && row.control !is SettingControl.Switch) FieldLabel(row.title, Modifier.semanticsOfLabel(row))
                Field(row, end, onChoose = {
                    when {
                        onChoose != null -> onChoose()

                        // Nobody wants to pass all other options to get to the button.
                        isAlone && isTelevision -> frame?.focus?.moveToButtons()
                    }
                })
                FieldTexts(row)
                if (isAlone && row.isTyped) PhoneCode()
            }
        }
        row.note?.let { FieldHelp(it) }
        if (row.needsRestart) FieldHelp(NEEDS_RESTART)
        if (row.default != null && row.isEnabled) {
            FormButton(
                text = "Restore default: ${row.default}",
                onClick = row.onRestore,
                icon = Icons.Rounded.RestartAlt,
                modifier = Modifier.padding(top = Space.xs).takesFormFocus(),
            )
        }
    }
}

private fun Modifier.semanticsOfLabel(row: SettingRow): Modifier =
    when (row.control) {
        is SettingControl.Text, is SettingControl.Secret -> clearAndSetSemantics {}
        else -> this
    }

/** What was entered but isn't saved yet can only be shown in the way that it was typed. */
private val SettingRow.presentText: String?
    get() = when (val control = control) {
        is SettingControl.Text -> {
            control.text.ifEmpty { null }
        }

        is SettingControl.FileName -> {
            control.presets.find { it.value == control.pattern }?.title ?: control.pattern
        }

        is SettingControl.Folder -> {
            control.path.ifEmpty { control.none }
        }

        is SettingControl.Choice -> {
            control.options.find { it.value == control.selected }?.title
        }

        is SettingControl.Choices -> {
            control.options
                .filter { it.value in control.selected }
                .joinToString { it.title }
                .ifEmpty { "None" }
        }

        is SettingControl.Entries -> {
            control.entries.joinToString { listOfNotNull(it.text, it.unit?.plural).joinToString(" ") }.ifEmpty { control.none }
        }

        is SettingControl.Number -> {
            val amount = control.amount
            if (amount == null) {
                control.choices.find { it.value == control.selected }?.title
            } else {
                listOfNotNull(amount.text, amount.unit?.plural ?: control.unit).joinToString(" ")
            }
        }

        is SettingControl.Secret -> {
            when {
                control.isRemoved -> "Not set"
                control.entered.isNotEmpty() -> "•".repeat(control.entered.length)
                control.isSaved -> "Saved"
                else -> "Not set"
            }
        }

        else -> {
            text
        }
    }

/** A field that takes the place of the whole form, where Back leads back. */
@Composable
private fun OpenField(
    open: String,
    row: SettingRow,
    modifier: Modifier = Modifier,
) {
    val frame = LocalFormFrame.current ?: return
    val control = row.control
    if (open != row.id) {
        val hours = (control as? SettingControl.Hours)?.hours
        if (hours != null) HourList(open, hours, onChange = { row.onEdit(SettingInput.Values(it)) }, modifier)
        // Somebody else saved another value meanwhile.
        LaunchedEffect(hours == null) { if (hours == null) frame.close() }
        return
    }
    val undo = remember(open) { row.onRemember() }
    val isPressed = control is SettingControl.Choice || (control is SettingControl.Number && control.amount == null)
    FormPartEffect(
        part = FormPart(
            id = open,
            title = row.title,
            button = if (isPressed) PartButton.NONE else PartButton.DONE,
            doneText = if (control is SettingControl.Folder) USE_FOLDER else "Done",
        ),
        onBack = {
            // Another folder is only the answer when it was confirmed.
            if (control is SettingControl.Folder) row.onCancel()
            frame.close()
        },
        onDone = frame::close,
        onCancel = {
            undo()
            frame.close()
        },
    )
    Column(modifier.fillMaxWidth()) {
        Field(row, FieldEnd(hasNext = false, onDone = frame::close), onChoose = frame::close)
        FieldTexts(row)
        if (row.isTyped) PhoneCode()
    }
}

/** Below a field: what is wrong, or else what can be entered. */
@Composable
private fun FieldTexts(row: SettingRow) {
    // A pattern has it above its placeholders.
    val error = row.error.takeUnless { row.control is SettingControl.FileName }
    // Below the pad of a PIN there may be no space left for it.
    val shows = if (row.kind == FieldKind.PIN && LocalKeyFocus.current.isTelevision) Modifier.startsInView() else Modifier
    if (error != null) FieldError(error, shows) else row.range?.let { FieldHelp(it) }
    row.help?.let { FieldHelp(it) }
}

@Composable
private fun Field(
    row: SettingRow,
    end: FieldEnd,
    onChoose: () -> Unit,
) {
    fun edit(value: String) = row.onEdit(SettingInput.Values(value))
    when (val control = row.control) {
        is SettingControl.Switch -> {
            SwitchRow(row.title, control.isOn, { edit("$it") })
        }

        is SettingControl.Choice -> {
            OptionList(
                options = control.options,
                selected = control.selected,
                onChoose = {
                    edit(it)
                    onChoose()
                },
                examples = control.examples,
                people = control.people,
            )
        }

        is SettingControl.Color -> {
            ColorList(
                control = control,
                onChoose = {
                    edit(it)
                    onChoose()
                },
            )
        }

        is SettingControl.Choices -> {
            CheckList(control, { row.onEdit(SettingInput.Values(it)) })
        }

        is SettingControl.Number -> {
            NumberInput(control, row.onEdit, row.title, end, error = row.error, onChoose = onChoose)
        }

        is SettingControl.Hours -> {
            HoursInput(row.id, control, ::edit)
        }

        is SettingControl.Text -> {
            TextInput(
                value = control.text,
                onValueChange = ::edit,
                name = row.title,
                end = end,
                keyboard = row.kind.keyboard(end.action),
                error = row.error,
                example = control.example,
                maxLength = row.maxLength,
                isMono = row.kind.isMono,
                contentType = ContentType.Username.takeIf { row.kind == FieldKind.USERNAME },
            )
        }

        is SettingControl.Secret -> {
            SecretEntry(row, control, end)
        }

        is SettingControl.Entries -> {
            EntryList(control, { row.onEdit(SettingInput.Amounts(it)) }, row.title, row.kind, end, error = row.error)
        }

        is SettingControl.Folder -> {
            FolderInput(control.path, ::edit, control, row.title, end, error = row.error)
        }

        is SettingControl.FileName -> {
            FileNameInput(control, ::edit, row.title, end, error = row.error)
        }

        SettingControl.Action -> {
            FormButton(row.title, row.onRun, Modifier.fillMaxWidth().takesFormFocus(), isBusy = row.isSaving)
        }

        is SettingControl.Link -> {
            LinkButton(row.title, control.address)
        }

        is SettingControl.Info, is SettingControl.Unsupported, null -> {
            FixedValue(row)
        }
    }
}

/** Something that only can be read. */
@Composable
private fun FixedValue(row: SettingRow) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        val isFixed = row.control is SettingControl.Info || row.control == null
        Text(row.title, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.alpha(if (isFixed) 1f else 0.6f))
        val style = MaterialTheme.typography.bodyMedium
        when (val control = row.control) {
            null -> Skeleton { SkeletonBox(Modifier.size(120.dp, 14.dp)) }
            is SettingControl.Info -> Text(control.text, style = style, color = colors.onSurfaceVariant)
            is SettingControl.Unsupported -> Text("${control.text}\n$UNKNOWN_TYPE", style = style, color = colors.onSurfaceVariant)
            else -> row.text?.let { Text(it, style = style, color = colors.onSurfaceVariant) }
        }
        row.lockedBy?.let { Text(it, style = style, color = colors.onSurfaceVariant) }
    }
}

@Composable
private fun LinkButton(
    title: String,
    address: String,
) {
    if (LocalKeyFocus.current.isTelevision) {
        // TVs have no browser.
        QrText(address, "QR code of $title", title, address)
    } else {
        val browser = LocalUriHandler.current
        FormButton(
            text = title,
            onClick = { ignoreFailure { browser.openUri(address) } },
            modifier = Modifier.takesFormFocus(),
            icon = Icons.AutoMirrored.Rounded.OpenInNew,
        )
    }
}

/** What the last try to save or to test said, for a [FormFrame]. */
internal val SettingFormModel.answer: (@Composable () -> Unit)?
    get() {
        if (error == null && testResult == null) return null
        return {
            Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                error?.let { FormProblem(it) }
                testResult?.let { ResultText(it) }
            }
        }
    }

/** What an action or test did. */
@Composable
internal fun ResultText(
    result: SettingActionResult,
    modifier: Modifier = Modifier,
) {
    if (!result.isSuccessful) {
        FieldError(result.text, modifier)
        return
    }
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        Box(Modifier.height(20.dp)) {
            Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = SuccessColor, modifier = Modifier.size(18.dp))
        }
        Text(result.text, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
    }
}
