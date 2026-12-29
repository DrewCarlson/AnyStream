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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.CardLink
import anystream.components.Chips
import anystream.components.ChoiceChip
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.EmptyState
import anystream.components.ErrorBar
import anystream.components.ErrorState
import anystream.components.OverflowMenu
import anystream.components.activity.BiIcon
import anystream.components.settings.FooterButton
import anystream.components.settings.QuestionFrame
import anystream.models.RequestFilter
import anystream.models.api.REQUEST_ANSWER_LENGTH_MAX
import anystream.presentation.requests.ApproveAllModel
import anystream.presentation.requests.DenialModel
import anystream.presentation.requests.RequestAction
import anystream.presentation.requests.RequestReviewModel
import anystream.presentation.requests.RequestRow
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.label
import anystream.presentation.requests.scopeLabel
import anystream.routing.address
import anystream.screens.settings.sections.LoadingText
import anystream.screens.settings.sections.SettingsButton
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.Ul

/** What all users have requested, and what can be done about it. */
@Composable
internal fun RequestsTab(
    model: RequestsToReviewModel,
    canConfigure: Boolean,
) {
    ShowFeedback(model.feedback)
    // What was asked for, all requests or only those that are still waiting.
    var isApprovingAll by remember { mutableStateOf(false) }
    var isApprovingWaiting by remember { mutableStateOf(false) }
    val approveAll = model.approveAll
    if (isApprovingAll) ApproveAllQuestion(approveAll) { isApprovingAll = false }
    if (isApprovingWaiting) ApproveAllQuestion(model.waiting) { isApprovingWaiting = false }
    model.review?.let { ReviewDialog(it) }
    model.denial?.let { DenialDialog(it) }
    model.releases?.let { RequestReleasesDialog(it, canConfigure) }
    model.question?.let { question ->
        QuestionFrame(
            title = question.title,
            text = question.text,
            confirm = question.confirm,
            onConfirm = question.onConfirm,
            onDismiss = question.onDismiss,
        )
    }
    Div({ classes("as-request-filters") }) {
        Chips("Show") {
            RequestFilter.entries.forEach { filter ->
                key(filter) { ChoiceChip(filter.label, filter == model.filter) { model.onFilter(filter) } }
            }
        }
        if (approveAll != null) {
            val action = ContextMenuItem.action(ApproveAllModel.LABEL, icon = "bi-check-all") { isApprovingAll = true }
            OverflowMenu(listOf(listOf(action)), label = "More for requests", tooltip = "More")
        }
    }
    model.waiting?.let { waiting ->
        Div({
            classes("as-automation-notice")
            attr("role", "status")
        }) {
            BiIcon("bi-info-circle")
            Span { Text(waiting.text) }
            SettingsButton(ApproveAllModel.LABEL) { isApprovingWaiting = true }
        }
    }
    RequestRows(model)
}

/** @param all null when somebody else was faster, then the question doesn't come back with the next request. */
@Composable
private fun ApproveAllQuestion(
    all: ApproveAllModel?,
    onClose: () -> Unit,
) {
    if (all == null) {
        LaunchedEffect(Unit) { onClose() }
        return
    }
    QuestionFrame(
        title = all.question,
        text = all.note,
        confirm = ApproveAllModel.LABEL,
        onConfirm = {
            onClose()
            all.onApprove()
        },
        onDismiss = onClose,
    )
}

@Composable
private fun RequestRows(model: RequestsToReviewModel) {
    val rows = model.requests
    val focus = rememberRowFocus(rows?.map { it.key }) { id -> rows.orEmpty().any { it.key == id && it.isBusy } }
    val isDialogOpen = model.review != null || model.denial != null || model.releases != null || model.question != null
    LaunchedEffect(isDialogOpen) { if (isDialogOpen) focus.hold() else focus.release() }
    val failure = model.failure
    if (rows == null) {
        if (failure != null) ErrorState(failure, onRetry = model.onRetry) else LoadingText()
        return
    }
    if (rows.isEmpty()) EmptyState("bi-check-circle", model.emptyTitle)
    Ul({
        classes("list-unstyled")
        attr("aria-label", "Requests")
        ref {
            focus.list = it
            onDispose { focus.list = null }
        }
    }) {
        rows.forEach { row ->
            key(row.key) {
                RequestRowView(row) { action ->
                    focus.note(row.key)
                    row.onAction(action)
                }
            }
        }
    }
    if (failure != null) {
        ErrorBar(failure, model.onRetry)
    } else if (model.hasMore) {
        MoreButton(model.isLoadingMore, model.onLoadMore)
    }
}

@Composable
private fun RequestRowView(
    row: RequestRow,
    onAction: (RequestAction) -> Unit,
) {
    val request = row.request
    Li({
        classes("as-setting-row", "as-download", "is-title")
        attr("tabindex", "-1")
    }) {
        RequestPoster(request)
        Div({ classes("as-setting-text") }) {
            Div({ classes("as-setting-label") }) {
                CardLink(row.route.address, { classes("as-download-title") }) { Text(request.title) }
                request.year?.let { Span({ classes("as-wanted-year") }) { Text(it.toString()) } }
            }
            Div({ classes("as-setting-hint") }) { Text(listOfNotNull(row.scope, row.asked).joinToString(" · ")) }
            row.status?.let { RequestStatusText(it) }
            row.issue?.let { Div({ classes(if (row.isIssueExpected) "as-setting-hint" else "as-release-reason") }) { Text(it) } }
            row.earlier?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
        }
        if (row.buttons.isNotEmpty()) {
            Div({ classes("as-download-action", "as-wanted-actions", "as-request-actions") }) {
                row.buttons.forEach { action ->
                    key(action) { SettingsButton(action.label, "${action.label}: ${request.title}", !row.isBusy) { onAction(action) } }
                }
            }
        }
        if (row.menu.isNotEmpty()) {
            Div({ classes("as-setting-actions") }) {
                val (ending, others) = row.menu.partition { it == RequestAction.DENY || it == RequestAction.STOP_LOOKING }
                val groups = listOf(others, ending).map { actions ->
                    actions.map { ContextMenuItem.action(it.label, icon = it.icon, disabled = row.isBusy) { onAction(it) } }
                }
                OverflowMenu(groups, label = "More for ${request.title}", tooltip = "More")
            }
        }
    }
}

private val RequestAction.icon: String
    get() = when (this) {
        RequestAction.APPROVE -> "bi-check-lg"
        RequestAction.CHOOSE_RELEASE -> "bi-search"
        RequestAction.DENY -> "bi-x-circle"
        RequestAction.OPTIONS -> "bi-sliders"
        RequestAction.TRY_AGAIN -> "bi-arrow-repeat"
        RequestAction.FIND_REST -> "bi-download"
        RequestAction.SHOW_DOWNLOAD -> "bi-cloud-download"
        RequestAction.STOP_LOOKING -> "bi-eye-slash"
    }

/** What an approval means, and where the files go. */
@Composable
private fun ReviewDialog(model: RequestReviewModel) {
    val request = model.item.request
    val title = listOfNotNull(request.title, request.year?.let { "($it)" }).joinToString(" ")
    DialogFrame("Approve $title", model.onClose, attrs = { classes("as-form-dialog") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header", "as-request-review") }) {
                RequestPoster(request)
                Div {
                    H2({
                        tabIndex(-1)
                        attr("autofocus", "")
                    }) { Text(title) }
                    Div({ classes("as-setting-hint") }) { Text(listOfNotNull(request.scopeLabel, model.asked).joinToString(" · ")) }
                }
            }
            Div({ classes("as-form-body") }) {
                ReviewContent(model)
                model.error?.let { DialogError(it) }
            }
            Div({ classes("as-form-footer") }) {
                FooterButton("Cancel", onClick = model.onClose)
                FooterButton(RequestAction.CHOOSE_RELEASE.label, isEnabled = !model.isBusy, onClick = model.onChooseRelease)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Button)
                    if (!model.canApprove || model.isBusy) disabled()
                    onClick { model.onApprove() }
                }) {
                    if (model.isBusy) Span({ classes("spinner-border", "spinner-border-sm") })
                    Text(model.confirmLabel)
                }
            }
        }
    }
}

@Composable
private fun ReviewContent(model: RequestReviewModel) {
    val onRetry = model.onRetry
    val summary = model.summary
    when {
        summary != null -> {
            P({ if (model.hasLittleSpace) classes("as-request-warning") }) { Text(summary) }
        }

        onRetry != null -> {
            SettingsButton("Try again", onClick = onRetry)
            return
        }

        model.isLoading -> {
            LoadingText()
            return
        }
    }
    model.release?.let { P { Text(it) } }
    Div({ classes("as-release-target") }) {
        ChoiceField("Library", model.library, !model.isBusy)
        ChoiceField("Quality", model.quality, !model.isBusy)
    }
    model.notes.forEach { P({ classes("as-setting-hint", "mt-3", "mb-0") }) { Text(it) } }
}

@Composable
private fun DenialDialog(model: DenialModel) {
    Dialog(model.question, model.onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                if (!model.isBusy) model.onDeny()
            }
        }) {
            Label(null, { classes("as-dialog-field") }) {
                Text("Reason (optional)")
                TextArea(model.reason) {
                    classes("form-control")
                    attr("rows", "3")
                    maxLength(REQUEST_ANSWER_LENGTH_MAX)
                    if (model.isBusy) disabled()
                    onInput { model.onReasonChanged(it.value) }
                }
            }
            P({ classes("as-setting-hint", "mt-2", "mb-0") }) { Text(model.note) }
            model.error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(model.onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (model.isBusy) disabled()
                }) { Text(RequestAction.DENY.label) }
            }
        }
    }
}
