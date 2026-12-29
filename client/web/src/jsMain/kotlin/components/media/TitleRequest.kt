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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardLink
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.settings.QuestionFrame
import anystream.presentation.requests.AskModel
import anystream.presentation.requests.RequestFormModel
import anystream.presentation.requests.TitleProgress
import anystream.presentation.requests.TitleStatusModel
import anystream.presentation.requests.TitleStep
import anystream.presentation.requests.withdrawQuestion
import anystream.presentation.server.text
import anystream.screens.CancelButton
import anystream.screens.DownloadsTab
import anystream.screens.ShowFeedback
import anystream.screens.settings.sections.Choice
import anystream.screens.settings.sections.Choices
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.css.percent
import org.jetbrains.compose.web.css.width
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/**
 * How a title gets here: the request of the user, or the download of the server.
 *
 * @param isExplained whether [WantedLines] say it better when nothing is downloaded.
 */
@Composable
internal fun TitleStatusLine(
    status: TitleStatusModel,
    canPlay: Boolean,
    isExplained: Boolean = false,
) {
    val text = status.text
    val acquisition = status.acquisition
    // It can change while somebody looks at it.
    val goesOn = status.request != null || acquisition?.text(canPlay) != null
    val progress = status.progress
    // Only those who manage downloads get its id, others can't open that page.
    val address = DownloadsTab.QUEUE.path.takeIf { goesOn && acquisition?.acquisitionId != null }
    if (progress != null) {
        TitleProgressView(progress, address)
    } else if (text != null && (goesOn || !isExplained)) {
        Div({ classes("as-media-download") }) {
            P({
                classes("as-media-availability")
                if (goesOn) attr("role", "status")
            }) {
                if (address == null) Text(text) else CardLink(address, { classes("as-download-link") }) { Text(text) }
            }
            status.detail?.let { P({ classes("as-media-answer") }) { Text(it) } }
        }
    }
    status.requestedBy?.let { requesters ->
        P({ classes("as-media-availability") }) {
            CardLink(DownloadsTab.REQUESTS.path, { classes("as-download-link") }) { Text(requesters) }
        }
    }
}

/**
 * What a title is waiting for, with a bar while something goes on.
 *
 * @param address of the page with the download.
 */
@Composable
internal fun TitleProgressView(
    progress: TitleProgress,
    address: String? = null,
) {
    Div({ classes(listOfNotNull("as-title-progress", "is-busy".takeIf { progress.isBusy })) }) {
        Div({ classes("as-title-progress-head") }) {
            Span(
                { classes(listOfNotNull("as-title-progress-icon", "is-busy".takeIf { progress.isBusy })) },
            ) { MediaIcon(progress.step.icon) }
            Span({
                classes("as-title-progress-label")
                attr("role", "status")
            }) {
                if (address == null) Text(progress.label) else CardLink(address, { classes("as-download-link") }) { Text(progress.label) }
            }
            progress.percent?.let { Span({ classes("as-title-progress-percent") }) { Text(it) } }
        }
        val fraction = progress.fraction
        if (fraction != null || progress.isBusy) {
            Div({
                classes(listOfNotNull("as-title-progress-bar", "is-unknown".takeIf { fraction == null }))
                attr("aria-hidden", "true")
            }) { Div({ if (fraction != null) style { width((fraction * 100).percent) } }) }
        }
        listOfNotNull(progress.facts, progress.note).forEach { P { Text(it) } }
    }
}

private val TitleStep.icon: String
    get() = when (this) {
        TitleStep.WAITING -> "hourglass-split"
        TitleStep.SEARCHING -> "search"
        TitleStep.DOWNLOADING -> "cloud-arrow-down-fill"
        TitleStep.IMPORTING -> "collection-play-fill"
        TitleStep.PROBLEM -> "exclamation-circle"
    }

/** @param progress from 0 to 1, which the text next to it says as well. */
@Composable
internal fun DownloadProgress(progress: Float) {
    Div({
        classes("as-download-progress")
        attr("aria-hidden", "true")
    }) { Div({ style { width((progress * 100).percent) } }) }
}

/** @param isMain whether it's in place of the button to play, as long as there is no file. */
@Composable
internal fun PlayWhenReadyButton(
    isMain: Boolean = true,
    onClick: () -> Unit,
) {
    Button({
        classes(if (isMain) "as-media-play" else "as-btn-secondary")
        type(ButtonType.Button)
        onClick { onClick() }
    }) {
        if (isMain) MediaIcon("play-fill")
        Text("Play when ready")
    }
}

@Composable
internal fun AskButton(ask: AskModel) {
    Button({
        classes("as-media-play")
        type(ButtonType.Button)
        if (ask.isSending) disabled()
        onClick { ask.onClick() }
    }) {
        MediaIcon("plus-lg")
        Text(ask.label)
    }
}

/** Shows the dialogs and messages of the request, and returns what belongs in the menu of the page. */
@Composable
internal fun rememberRequestMenu(status: TitleStatusModel): List<ContextMenuItem> {
    ShowFeedback(status.feedback)
    status.form?.let { RequestForm(it) }
    status.question?.let { question ->
        QuestionFrame(
            title = question.title,
            text = question.text,
            confirm = question.confirm,
            onConfirm = question.onConfirm,
            onDismiss = question.onDismiss,
        )
    }
    var isWithdrawing by remember { mutableStateOf(false) }
    val request = status.request
    val onWithdraw = status.onWithdraw
    // The question doesn't come back by itself.
    LaunchedEffect(onWithdraw == null) { if (onWithdraw == null) isWithdrawing = false }
    if (isWithdrawing && request != null && onWithdraw != null) {
        QuestionFrame(
            title = request.withdrawQuestion,
            text = null,
            confirm = WITHDRAW,
            onConfirm = {
                isWithdrawing = false
                onWithdraw()
            },
            onDismiss = { isWithdrawing = false },
        )
    }
    return listOfNotNull(
        status.ask?.takeIf { !it.isMain }?.let { ask ->
            ContextMenuItem.action(ask.menuLabel, icon = "bi-plus-lg", disabled = ask.isSending, onClick = ask.onClick)
        },
        onWithdraw?.let { ContextMenuItem.action(WITHDRAW, icon = "bi-x-circle") { isWithdrawing = true } },
    )
}

internal const val WITHDRAW = "Withdraw request"

@Composable
private fun RequestForm(form: RequestFormModel) {
    Dialog(form.heading, form.onClose) {
        Choices(
            label = form.heading,
            name = "request-scope",
            options = form.choices.map { choice ->
                Choice(choice.scope, choice.label, listOfNotNull(choice.text, choice.note).joinToString(" · "), choice.isEnabled)
            },
            selected = form.choices.find { it.isSelected }?.scope,
            isEnabled = !form.isSending,
            onSelect = { scope -> scope?.let(form.onSelect) },
        )
        form.error?.let { DialogError(it) }
        Div({ classes("as-dialog-actions") }) {
            CancelButton(form.onClose)
            Button({
                classes("as-btn-primary")
                type(ButtonType.Button)
                if (!form.canSend || form.isSending) disabled()
                onClick { form.onSend() }
            }) { Text(form.confirmLabel) }
        }
    }
}
