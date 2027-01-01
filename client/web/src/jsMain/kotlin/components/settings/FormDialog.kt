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
package anystream.components.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.OverflowMenu
import anystream.components.activity.BiIcon
import anystream.presentation.settings.pages.FormSection
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingFormModel
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingQuestion
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Fieldset
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLElement
import org.w3c.dom.events.Event
import org.jetbrains.compose.web.attributes.onSubmit as submitted

/** More of them are in a menu. */
private const val MAX_BUTTONS = 2

/** Why something can't go on, with a button for what can be done about it. */
internal class FormProblem(
    val text: String,
    val actionText: String? = null,
    val onAction: () -> Unit = {},
)

/**
 * A form that is saved as a whole. Leaving it asks first when something was changed.
 *
 * @param onClose leaves it without asking.
 * @param onBack leads to what was before it, also without asking. Then its button is there in place of "Cancel".
 * @param actions what else can be done with the thing that is edited. Is at the left of the buttons.
 * @param content below the fields.
 */
@Composable
internal fun FormDialog(
    title: String,
    form: SettingFormModel,
    onClose: () -> Unit = form.onDismiss,
    onBack: (() -> Unit)? = null,
    actions: List<ThingAction> = emptyList(),
    help: String? = form.help,
    mainText: String = form.mainText,
    isUnsaved: Boolean = form.hasChanges,
    canClose: Boolean = true,
    warning: String? = null,
    problem: FormProblem? = form.onSaveAnyway?.let { FormProblem(form.error.orEmpty(), "Save anyway", it) },
    content: @Composable () -> Unit = {},
) {
    /** Where to go once the user has agreed to lose the changes. */
    var leaving by remember { mutableStateOf<(() -> Unit)?>(null) }
    // A list or folder that needs all of the space, with a way back to the form.
    var openRow by remember { mutableStateOf<String?>(null) }
    var lastOpenRow by remember { mutableStateOf<String?>(null) }
    val row = form.rows.find { it.id == openRow }

    /** Whether the form is or was last busy with a test, and not with saving. */
    var isTesting by remember { mutableStateOf(false) }

    fun leave(onLeave: () -> Unit) {
        if (!canClose) return
        // What is being saved is saved in any case.
        val isSaving = form.isBusy && !isTesting
        if (isUnsaved && !isSaving) leaving = onLeave else onLeave()
    }
    // Nothing else is asked for, so its folders are shown at once.
    val onlyRow = form.rows.singleOrNull()
    val onlyFolder = onlyRow?.control as? SettingControl.Folder
    if (onlyFolder != null) {
        DialogFrame(title, onClose, attrs = { classes("as-form-dialog") }) {
            FolderEditor(
                row = onlyRow,
                control = onlyFolder,
                leaveText = "Cancel",
                title = title,
                help = help,
                isBusy = form.isBusy,
                error = onlyRow.error ?: form.error,
                onLeave = onClose,
            ) { path ->
                onlyRow.onEdit(SettingInput.Values(path))
                form.onSave()
            }
        }
        return
    }
    AskBeforeUnload(isUnsaved)
    DialogFrame(
        title = title,
        onClose = { if (row != null) openRow = null else leave(onClose) },
        attrs = { classes("as-form-dialog") },
    ) {
        FormPart(
            title = title,
            help = help,
            isHidden = row != null,
            returnTo = lastOpenRow,
            isBusy = form.isBusy,
            onSubmit = {
                isTesting = false
                form.onSave()
            },
            errorCount = form.errorCount,
            firstError = form.firstError,
            answers = {
                FormAnswers(form, problem) {
                    if (!form.isBusy) isTesting = false
                    problem?.onAction()
                }
            },
            footer = {
                FormButtons(form, mainText, actions, isTesting, onTest = {
                    isTesting = true
                    form.onTest?.invoke()
                }) {
                    if (onBack == null) {
                        FooterButton("Cancel", isEnabled = canClose) { leave(onClose) }
                    } else {
                        FooterButton("Back", isEnabled = canClose && !form.isBusy) { leave(onBack) }
                    }
                }
            },
        ) {
            if (warning != null) Alert(warning)
            // The answer has the same warning, with what can be done about it.
            val shown = form.rows.filter { (it.control as? SettingControl.Info)?.text?.let(problem?.text.orEmpty()::contains) != true }
            FormRows(
                form = form.copy(rows = shown),
                onOpen = { id ->
                    openRow = id
                    lastOpenRow = id
                },
            )
            content()
        }
        if (row != null) ValueEditor(row, isInForm = true, onClose = { openRow = null })
        leaving?.let { onLeave ->
            DiscardQuestion(
                onKeep = { leaving = null },
                onDiscard = {
                    leaving = null
                    onLeave()
                },
            )
        }
    }
}

@Composable
private fun FormRows(
    form: SettingFormModel,
    onOpen: (id: String) -> Unit,
) {
    val sections = form.sections
    val sectionIds = sections.flatMapTo(mutableSetOf()) { it.ids }
    Rows(form.rows.filter { it.id !in sectionIds }, onOpen)
    sections.forEach { section ->
        val rows = form.rows.filter { it.id in section.ids }
        if (rows.isNotEmpty()) key(section.title) { FormSectionView(section, rows, form.errorCount, onOpen) }
    }
}

@Composable
private fun Rows(
    rows: List<SettingRow>,
    onOpen: (id: String) -> Unit,
) {
    if (rows.isEmpty()) return
    Div({ classes("as-form-rows") }) {
        rows.forEach { row -> key(row.id) { SettingRowView(row, isInForm = true, onOpen = { onOpen(row.id) }) } }
    }
}

@Composable
private fun FormSectionView(
    section: FormSection,
    rows: List<SettingRow>,
    errorCount: Int,
    onOpen: (id: String) -> Unit,
) {
    var isOpen by remember { mutableStateOf(!section.isAdvanced) }
    val hasError = rows.any { it.error != null }
    LaunchedEffect(errorCount, hasError) { if (hasError) isOpen = true }
    Div({ classes("as-form-section") }) {
        if (section.isAdvanced) {
            AdvancedButton(section.title, isOpen) { isOpen = !isOpen }
        } else {
            H3 { Text(section.title) }
        }
        // With an error at once, as its row gets the focus.
        if (!isOpen && !hasError) return@Div
        section.help?.let { P({ classes("as-setting-hint") }) { Text(it) } }
        section.table?.let { FormTableView(it, rows) } ?: Rows(rows, onOpen)
    }
}

@Composable
internal fun AdvancedButton(
    text: String,
    isOpen: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-settings-advanced")
        attr("type", "button")
        attr("aria-expanded", isOpen.toString())
        onClick { onClick() }
    }) {
        BiIcon("bi-chevron-right")
        Text(text)
    }
}

/** What the last try to save or to test answered. */
@Composable
private fun FormAnswers(
    form: SettingFormModel,
    problem: FormProblem?,
    onAction: () -> Unit,
) {
    val error = form.error
    when {
        problem != null && problem.text.isNotEmpty() -> Alert(problem.text) { ProblemButton(problem, onAction) }

        // The reason is at a field.
        problem != null -> Div({ classes("as-form-answer") }) { ProblemButton(problem, onAction) }

        error != null -> DialogError(error)
    }
    val result = form.testResult ?: return
    Div({
        classes("as-form-answer")
        classes(if (result.isSuccessful) "is-good" else "is-bad")
        attr("role", if (result.isSuccessful) "status" else "alert")
    }) {
        BiIcon(if (result.isSuccessful) "bi-check-circle" else "bi-exclamation-circle")
        Span { Text(result.text) }
    }
}

@Composable
private fun ProblemButton(
    problem: FormProblem,
    onAction: () -> Unit,
) {
    val text = problem.actionText ?: return
    Button({
        classes("as-btn-ghost")
        attr("type", "button")
        onClick { onAction() }
    }) { Text(text) }
}

@Composable
internal fun Alert(
    text: String,
    action: @Composable () -> Unit = {},
) {
    Div({
        classes("as-form-alert")
        attr("role", "alert")
    }) {
        BiIcon("bi-exclamation-circle")
        Div {
            Text(text)
            action()
        }
    }
}

@Composable
private fun FormButtons(
    form: SettingFormModel,
    mainText: String,
    actions: List<ThingAction>,
    isTesting: Boolean,
    onTest: () -> Unit,
    leaveButton: @Composable () -> Unit,
) {
    val canTest = form.onTest != null
    if (canTest) {
        FooterButton(if (form.isBusy && isTesting) "Testing\u2026" else "Test", isEnabled = !form.isBusy, onClick = onTest)
    }
    // The form tests what is entered, the action what was saved.
    ActionButtons(actions.filter { !canTest || it.id != "test" }, isEnabled = !form.isBusy)
    Span({ classes("as-form-space") })
    leaveButton()
    SubmitButton(if (form.isBusy && !isTesting) "Saving\u2026" else mainText, isEnabled = !form.isBusy)
}

@Composable
internal fun ActionButtons(
    actions: List<ThingAction>,
    isEnabled: Boolean = true,
) {
    if (actions.size <= MAX_BUTTONS) {
        actions.forEach { action ->
            val canRun = isEnabled && action.isEnabled && !action.isBusy
            FooterButton(action.title, canRun, action.isDangerous, action.help, onClick = action.onRun)
        }
    } else {
        OverflowMenu(actions.toMenu(isEnabled))
    }
}

/** What deletes comes last. */
internal fun List<ThingAction>.toMenu(isEnabled: Boolean = true): List<List<ContextMenuItem>> {
    val (dangerous, others) = partition { it.isDangerous }
    return listOf(others, dangerous).map { group ->
        group.map { action ->
            ContextMenuItem.action(
                label = action.title,
                icon = action.icon?.let(::actionIcon),
                danger = action.isDangerous,
                disabled = !isEnabled || !action.isEnabled || action.isBusy,
                onClick = action.onRun,
            )
        }
    }
}

@Composable
internal fun FooterButton(
    text: String,
    isEnabled: Boolean = true,
    isDangerous: Boolean = false,
    help: String? = null,
    hasFocus: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-btn-secondary")
        if (hasFocus) attr("autofocus", "")
        if (isDangerous) classes("is-dangerous")
        attr("type", "button")
        if (help != null) title(help)
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { Text(text) }
}

@Composable
internal fun SubmitButton(
    text: String,
    isEnabled: Boolean = true,
    onClick: () -> Unit = {},
) {
    Button({
        classes("as-btn-primary")
        attr("type", "submit")
        if (!isEnabled) disabled()
        onClick { onClick() }
    }) { Text(text) }
}

/**
 * The inside of a dialog with fields: the title and the [footer] stay, what is between them scrolls. Enter in a field does
 * what the main button does.
 *
 * @param answers what the last try to save or to test answered. Stays visible above the buttons.
 * @param returnTo the row that gets the focus when this isn't hidden any more.
 * @param errorCount moves the focus to the row [firstError] each time that it grows.
 */
@Composable
internal fun FormPart(
    title: String,
    help: String?,
    isHidden: Boolean = false,
    returnTo: String? = null,
    isBusy: Boolean = false,
    errorCount: Int = 0,
    firstError: String? = null,
    onSubmit: () -> Unit,
    answers: @Composable () -> Unit = {},
    footer: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    Form(attrs = {
        classes("as-form")
        attr("novalidate", "")
        if (isHidden) attr("hidden", "")
        submitted { event ->
            event.preventDefault()
            onSubmit()
        }
    }) {
        var body by remember { mutableStateOf<HTMLElement?>(null) }
        var wasBusy by remember { mutableStateOf(false) }
        var lastFocus by remember { mutableStateOf<HTMLElement?>(null) }
        LaunchedEffect(body) { body?.focusFirstControl() }
        LaunchedEffect(isBusy) {
            // The fields were off meanwhile, so none of them kept the focus.
            if (wasBusy && !isBusy && hasLostFocus) {
                val button = body?.parentElement?.querySelector("[type=submit]") as? HTMLElement
                (lastFocus?.takeIf { it.isConnected } ?: button)?.focusInPlace()
                // The button can be off as well.
                if (hasLostFocus) body?.focusFirstControl()
            }
            wasBusy = isBusy
        }
        LaunchedEffect(isHidden) { if (!isHidden && returnTo != null) body?.focusRow(returnTo) }
        LaunchedEffect(errorCount) { if (errorCount > 0 && firstError != null) body?.focusRow(firstError) }
        Div({ classes("as-form-header") }) {
            H2 { Text(title) }
            if (help != null) P({ classes("as-setting-hint") }) { Text(help) }
        }
        Div({
            classes("as-form-body")
            ref {
                body = it
                // Also the buttons below it.
                it.parentElement?.addEventListener("focusin", { event -> lastFocus = event.target as? HTMLElement })
                onDispose { body = null }
            }
        }) {
            Fieldset({ if (isBusy) attr("disabled", "") }) { content() }
        }
        Div({ classes("as-form-answers") }) { answers() }
        Div({ classes("as-form-footer") }) { footer() }
    }
}

/** For a page that is about to be left with something in a form that isn't saved. */
@Composable
internal fun DiscardQuestion(
    onKeep: () -> Unit,
    onDiscard: () -> Unit,
) {
    QuestionFrame(
        title = "Discard your changes?",
        text = null,
        confirm = "Discard",
        cancel = "Keep editing",
        onConfirm = onDiscard,
        onDismiss = onKeep,
    )
}

@Composable
internal fun QuestionDialog(question: ThingQuestion) {
    QuestionFrame(
        title = question.title,
        text = question.text,
        confirm = question.confirm,
        isBusy = question.isBusy,
        busyText = question.busyText,
        error = question.error,
        onConfirm = question.onConfirm,
        onDismiss = question.onDismiss,
    )
}

/**
 * The harmless button gets the focus.
 *
 * @param busyText what to tell while it's busy, because it can take long.
 */
@Composable
internal fun QuestionFrame(
    title: String,
    text: String?,
    confirm: String,
    cancel: String = "Cancel",
    isBusy: Boolean = false,
    busyText: String? = null,
    error: String? = null,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DialogFrame(title, onDismiss, attrs = { classes("as-form-dialog", "is-small") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) { H2 { Text(title) } }
            Div({ classes("as-form-body") }) {
                if (text != null) P { Text(text) }
                P({ attr("role", "status") }) { if (isBusy && busyText != null) Text(busyText) }
                if (error != null) DialogError(error)
            }
            Div({ classes("as-form-footer") }) {
                FooterButton(cancel, isEnabled = !isBusy, hasFocus = true, onClick = onDismiss)
                Button({
                    classes("as-btn-primary")
                    attr("type", "button")
                    if (isBusy) disabled()
                    onClick { onConfirm() }
                }) {
                    if (isBusy) Span({ classes("spinner-border", "spinner-border-sm") })
                    Text(confirm)
                }
            }
        }
    }
}

/** Closing the tab would lose what was entered. The browser has its own words for the question. */
@Composable
internal fun AskBeforeUnload(isUnsaved: Boolean) {
    DisposableEffect(isUnsaved) {
        val listener = { event: Event ->
            event.preventDefault()
            // Older browsers only ask when it is set.
            event.asDynamic().returnValue = true
        }
        if (isUnsaved) window.addEventListener("beforeunload", listener)
        onDispose { window.removeEventListener("beforeunload", listener) }
    }
}
