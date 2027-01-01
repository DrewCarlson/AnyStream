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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.DialogFrame
import anystream.components.IconButton
import anystream.components.activity.BiIcon
import anystream.libs.QRCodeImage
import anystream.presentation.settings.things.StepsEnd
import anystream.presentation.settings.things.StepsModel
import anystream.presentation.settings.things.ThingAction
import anystream.presentation.settings.things.ThingGroup
import anystream.presentation.settings.things.ThingPage
import anystream.presentation.settings.things.ThingRow
import anystream.presentation.settings.things.ThingsModel
import anystream.screens.settings.HoldUnsavedChanges
import kotlinx.browser.document
import kotlinx.browser.window
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.w3c.dom.HTMLInputElement

/**
 * What is open of a list, or something new.
 *
 * @param onClose leaves a thing without a form. Forms close themselves.
 */
@Composable
internal fun ThingDialog(
    model: ThingsModel,
    onClose: () -> Unit,
) {
    model.open?.let { page -> key(page.id) { PageDialog(page, onClose) } }
    model.steps?.let { steps ->
        val end = steps.end
        if (end == null) StepsDialog(steps) else EndDialog(end)
    }
    model.addSite?.let { AddSiteDialog(it) }
}

@Composable
private fun PageDialog(
    page: ThingPage,
    onClose: () -> Unit,
) {
    val form = page.form
    val question = page.question
    when {
        // Asked for in the menu of the list.
        question != null && form == null && page.text == null && page.groups.isEmpty() -> {
            return QuestionDialog(question)
        }

        form != null && page.groups.isEmpty() -> {
            FormDialog(
                title = page.title,
                form = form,
                actions = page.actions,
                help = listOfNotNull(page.text, form.help).distinct().joinToString("\n").ifEmpty { null },
                warning = page.warning,
            )
        }

        else -> {
            InfoDialog(page, onClose)
            if (form != null) key(form.id) { FormDialog(form.title, form) }
        }
    }
    if (question != null) QuestionDialog(question)
    page.rename?.let { RenameDialog(it) }
}

/** For what has no form, or saves each of its rows at once. */
@Composable
private fun InfoDialog(
    page: ThingPage,
    onClose: () -> Unit,
) {
    val groups = page.groups + page.advanced
    val shown = groups.flatMap { group -> group.rows.filterIsInstance<ThingRow.Run>().map { it.action.id } }
    DialogFrame(page.title, onClose, attrs = { classes("as-form-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                // Otherwise the first button gets the focus, which can be one that removes something.
                H2({
                    tabIndex(-1)
                    attr("autofocus", "")
                }) { Text(page.title) }
                page.text?.let { P({ classes("as-setting-hint") }) { Text(it) } }
            }
            Div({ classes("as-form-body") }) {
                page.warning?.let { Alert(it) }
                groups.forEach { GroupRows(it) }
            }
            Div({ classes("as-form-footer") }) {
                ActionButtons(page.actions.filter { it.id !in shown })
                Span({ classes("as-form-space") })
                FooterButton("Close", onClick = onClose)
            }
        }
    }
}

@Composable
private fun GroupRows(group: ThingGroup) {
    Div({ classes("as-thing-group") }) {
        group.title?.let { H3 { Text(it) } }
        group.help?.let { P({ classes("as-setting-hint") }) { Text(it) } }
        group.rows.forEachIndexed { index, row -> key(index) { RowView(row) } }
    }
}

@Composable
private fun RowView(row: ThingRow) {
    when (row) {
        is ThingRow.Topic -> Button({
            classes("as-setting-row")
            attr("type", "button")
            attr("aria-haspopup", "dialog")
            if (row.lockedBy != null) disabled()
            onClick { row.onOpen() }
        }) {
            RowText(row.title, row.lockedBy ?: row.help)
            row.text?.let { text ->
                Span({
                    classes("as-setting-value")
                    if (row.isMono) classes("is-mono")
                }) { Text(text) }
            }
            BiIcon("bi-chevron-right", listOf("as-row-chevron"))
        }

        is ThingRow.Switch -> Label(attrs = { classes("as-setting-row") }) {
            RowText(row.title, row.help, row.error)
            SwitchInput(
                isOn = row.isOn,
                attrs = {
                    attr("aria-label", row.title)
                    if (row.isSaving) attr("aria-busy", "true")
                    if (!row.isEnabled) attr("disabled", "")
                },
                onChange = row.onChange,
            )
        }

        is ThingRow.Info -> Div({ classes("as-setting-row") }) {
            val title = row.title
            if (title == null) {
                Div({ classes("as-setting-text", "as-setting-hint") }) { Text(row.text) }
            } else {
                RowText(title, help = null)
                Span({ classes("as-setting-value") }) { Text(row.text) }
            }
        }

        is ThingRow.Entry -> Div({ classes("as-setting-row", "is-entry") }) {
            BiIcon(settingIcon(row.icon))
            RowText(row.title, help = null)
            row.remove?.let { remove ->
                IconButton("bi-x-lg", "${remove.title} ${row.title}", isEnabled = remove.isEnabled && !remove.isBusy) { remove.onRun() }
            }
        }

        is ThingRow.Link -> LinkView(row.url)

        is ThingRow.Run -> RunRow(row.action, row)
    }
}

@Composable
private fun RunRow(
    action: ThingAction,
    row: ThingRow.Run,
) {
    Button({
        classes("as-setting-row")
        if (action.isDangerous) classes("is-dangerous")
        attr("type", "button")
        if (!action.isEnabled || action.isBusy) disabled()
        onClick { action.onRun() }
    }) {
        val result = row.result
        RowText(
            title = action.title,
            help = if (result?.isSuccessful == true) result.text else action.help,
            error = result?.text.takeIf { result?.isSuccessful == false },
        )
        if (action.isBusy) Span({ classes("spinner-border", "spinner-border-sm") })
    }
}

@Composable
private fun RowText(
    title: String,
    help: String?,
    error: String? = null,
) {
    Div({ classes("as-setting-text") }) {
        Div({ classes("as-setting-label") }) { Text(title) }
        if (help != null) Div({ classes("as-setting-hint") }) { Text(help) }
        if (error != null) {
            Div({
                classes("as-setting-problem")
                attr("role", "alert")
            }) { Text(error) }
        }
    }
}

/**
 * On the web there is a single step with all fields.
 *
 * @param onBack leads to what was before it, if there was something.
 */
@Composable
internal fun StepsDialog(
    steps: StepsModel,
    onBack: (() -> Unit)? = null,
) {
    FormDialog(
        title = steps.title,
        form = steps.form,
        onClose = steps.onClose,
        onBack = onBack,
        mainText = steps.mainText,
        isUnsaved = steps.isUnsaved,
        canClose = steps.canClose,
        problem = steps.problem?.let { problem ->
            when {
                steps.onSkip != null -> FormProblem(problem.text, problem.skipText, steps.onSkip ?: {})
                steps.count > 1 -> FormProblem(problem.text, problem.backText, steps.onSolve ?: {})
                else -> FormProblem(problem.text)
            }
        },
    )
}

/** What can only be seen now. Closing it any other way than with the main button asks, unless it was copied. */
@Composable
private fun EndDialog(end: StepsEnd) {
    var isAsking by remember { mutableStateOf(false) }
    var isCopied by remember { mutableStateOf(false) }

    fun close() {
        if (end.secret != null && !isCopied) isAsking = true else end.onDone()
    }
    DialogFrame(end.title, onClose = ::close, attrs = { classes("as-form-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2 { Text(end.title) }
                P({ classes("as-setting-hint") }) { Text(end.text) }
            }
            Div({ classes("as-form-body") }) {
                end.secret?.let { CopyField("Secret", it, onCopied = { isCopied = true }) }
                end.link?.let { link ->
                    if (end.hasQr) LinkView(link) else CopyField("Link", link)
                }
            }
            Div({ classes("as-form-footer") }) {
                Button({
                    classes("as-btn-primary")
                    attr("type", "button")
                    onClick { end.onDone() }
                }) { Text("Done") }
            }
        }
        if (isAsking) CopiedQuestion(onKeep = { isAsking = false }, onLeave = end.onDone)
    }
    val isLost = end.secret != null && !isCopied
    AskBeforeUnload(isLost)
    HoldUnsavedChanges(isLost, remember { window.location.pathname }, isShownOnce = true, onDiscard = {})
}

@Composable
private fun LinkView(url: String) {
    CopyField("Link", url)
    QRCodeImage(url, "QR code with the link", "as-end-qr")
}

/** For a secret that is about to disappear. */
@Composable
internal fun CopiedQuestion(
    onKeep: () -> Unit,
    onLeave: () -> Unit,
) {
    QuestionFrame(
        title = "Have you copied it?",
        text = "It won't be shown again.",
        confirm = "Close",
        cancel = "Go back",
        onConfirm = onLeave,
        onDismiss = onKeep,
    )
}

@Composable
private fun CopyField(
    label: String,
    text: String,
    onCopied: () -> Unit = {},
) {
    var field by remember { mutableStateOf<HTMLInputElement?>(null) }
    var hasCopied by remember { mutableStateOf(false) }
    var hasFailed by remember { mutableStateOf(false) }
    Div({ classes("as-copy") }) {
        Input(InputType.Text) {
            classes("form-control", "is-mono")
            attr("value", text)
            attr("readonly", "")
            attr("aria-label", label)
            ref {
                field = it
                onDispose { field = null }
            }
        }
        Button({
            classes("as-btn-secondary")
            attr("type", "button")
            onClick {
                hasCopied = field?.let(::copy) == true
                hasFailed = !hasCopied
                if (hasCopied) onCopied()
            }
        }) {
            Span({ attr("aria-live", "polite") }) { Text(if (hasCopied) "Copied" else "Copy") }
        }
    }
    if (hasFailed) Div({ classes("as-setting-hint") }) { Text("Your browser doesn't allow it. Copy the marked text yourself.") }
}

/** From the field itself, as nothing outside of an open dialog can be selected. */
private fun copy(field: HTMLInputElement): Boolean {
    field.select()
    return document.execCommand("copy")
}
