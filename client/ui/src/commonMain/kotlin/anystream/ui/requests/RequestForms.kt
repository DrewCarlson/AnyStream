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
package anystream.ui.requests

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.ImeAction
import anystream.models.api.REQUEST_ANSWER_LENGTH_MAX
import anystream.presentation.releases.VersionChoice
import anystream.presentation.requests.DenialModel
import anystream.presentation.requests.RequestFormModel
import anystream.presentation.requests.RequestReviewModel
import anystream.presentation.requests.RequestsToReviewModel
import anystream.presentation.requests.scopeLabel
import anystream.presentation.settings.pages.FieldKind
import anystream.ui.forms.FieldEnd
import anystream.ui.forms.FieldHelp
import anystream.ui.forms.FieldLabel
import anystream.ui.forms.FormAction
import anystream.ui.forms.FormButton
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.forms.OptionRow
import anystream.ui.forms.QuestionDialog
import anystream.ui.forms.TextInput
import anystream.ui.forms.keyboard
import anystream.ui.server.WarningColor
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus

/** What to request of a show. */
@Composable
internal fun RequestForm(model: RequestFormModel) {
    FormFrame(
        title = model.heading,
        mainText = model.confirmLabel,
        onMain = model.onSend,
        onClose = model.onClose,
        hasChanges = false,
        isBusy = model.isSending,
        isLow = true,
        canSend = model.canSend,
    ) {
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(Space.xs)) {
            model.choices.forEach { choice ->
                key(choice.scope) {
                    OptionRow(
                        title = choice.label,
                        isChosen = choice.isSelected,
                        onChoose = { model.onSelect(choice.scope) },
                        detail = listOfNotNull(choice.text, choice.note).joinToString("\n"),
                        isEnabled = choice.isEnabled,
                    )
                }
            }
        }
        model.error?.let { FormProblem(it, Modifier.padding(top = Space.m)) }
    }
}

/** What an approval means, and where the download goes. */
@Composable
internal fun RequestReview(model: RequestReviewModel) {
    val request = model.item.request
    // Nobody could find a release there with a remote control.
    val isTelevision = LocalKeyFocus.current.isTelevision
    FormFrame(
        title = "Approve request",
        mainText = model.confirmLabel,
        onMain = model.onApprove,
        onClose = model.onClose,
        hasChanges = false,
        isBusy = model.isBusy,
        second = if (isTelevision) null else FormAction("Choose a release", model.onChooseRelease),
        canSend = model.canApprove,
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.m), verticalAlignment = Alignment.CenterVertically) {
            RequestPoster(request)
            Column(Modifier.weight(1f), Arrangement.spacedBy(Space.xxs)) {
                Text(request.nameWithYear, style = MaterialTheme.typography.titleMedium)
                request.scopeLabel?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                Text(model.asked, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
        Column(Modifier.fillMaxWidth().padding(top = Space.m), Arrangement.spacedBy(Space.xxs)) {
            model.release?.let { Text(it, style = MaterialTheme.typography.bodyLarge) }
            model.summary?.let {
                val color = if (model.hasLittleSpace) WarningColor else colors.onSurface
                Text(it, style = MaterialTheme.typography.bodyLarge, color = color)
            }
            if (model.isLoading && model.summary == null) SecondaryText("Loading…")
            model.notes.forEach { SecondaryText(it) }
            if (isTelevision) SecondaryText(RequestsToReviewModel.CHOOSE_ELSEWHERE)
        }
        model.library?.let { Choice("Library", it) }
        model.quality?.let { Choice("Quality", it) }
        model.error?.let { error ->
            FormProblem(
                text = error,
                modifier = Modifier.padding(top = Space.m),
                action = model.onRetry?.let { { FormButton("Try again", it) } },
            )
        }
    }
}

@Composable
private fun <T> Choice(
    name: String,
    choice: VersionChoice<T>,
) {
    if (!choice.isShown) return
    Column(Modifier.padding(top = Space.l)) {
        FieldLabel(name)
        Column(Modifier.selectableGroup(), Arrangement.spacedBy(Space.xs)) {
            choice.options.forEach { (option, label) ->
                OptionRow(label, isChosen = option == choice.selected, onChoose = { choice.onSelect(option) })
            }
        }
    }
}

/** Asks for the reason, except on a TV, where typing takes long. */
@Composable
internal fun DenialForm(model: DenialModel) {
    if (LocalKeyFocus.current.isTelevision) {
        return QuestionDialog(
            title = model.question,
            text = null,
            confirm = "Deny",
            onDismiss = model.onClose,
            onConfirm = model.onDeny,
            isBusy = model.isBusy,
            error = model.error,
        )
    }
    FormFrame(
        title = model.question,
        mainText = "Deny",
        onMain = model.onDeny,
        onClose = model.onClose,
        hasChanges = false,
        isBusy = model.isBusy,
        isLow = true,
    ) {
        FieldLabel(REASON_LABEL)
        TextInput(
            value = model.reason,
            onValueChange = model.onReasonChanged,
            name = REASON_LABEL,
            end = FieldEnd(hasNext = false, onDone = model.onDeny),
            keyboard = FieldKind.TEXT.keyboard(ImeAction.Default),
            maxLength = REQUEST_ANSWER_LENGTH_MAX,
            lines = 3,
        )
        FieldHelp(model.note, Modifier.padding(bottom = Space.s))
        model.error?.let { FormProblem(it, Modifier.padding(top = Space.m)) }
    }
}

private const val REASON_LABEL = "Reason (optional)"
