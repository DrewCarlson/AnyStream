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
package anystream.ui.policies

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import anystream.presentation.policies.PolicySetupModel
import anystream.ui.components.EmptyState
import anystream.ui.components.ErrorState
import anystream.ui.forms.ClosingQuestion
import anystream.ui.forms.FormAction
import anystream.ui.forms.FormFrame
import anystream.ui.forms.FormProblem
import anystream.ui.settings.LoadingRows
import anystream.ui.theme.Corners
import anystream.ui.theme.Space
import anystream.ui.theme.colors
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.WindowSize
import anystream.ui.util.scrollsWithKeys
import anystream.ui.util.windowSize

private const val TITLE = "Set up policies"

private val LEAVING = ClosingQuestion("Leave the setup?", stay = "Stay", leave = "Leave", text = "Nothing is saved yet.")

/** A few questions, one at a time, and what follows from the answers. */
@Composable
internal fun PolicySetupFrame(
    model: PolicySetupModel,
    onClose: () -> Unit,
) {
    val question = model as? PolicySetupModel.Question
    val result = model as? PolicySetupModel.Result
    val isTelevision = LocalKeyFocus.current.isTelevision
    val isFirst = question?.index == 0
    // Dialogs have a button to close them.
    val hasSkip = isFirst && (isTelevision || windowSize == WindowSize.COMPACT)
    FormFrame(
        title = TITLE,
        mainText = when {
            result != null -> result.saveText

            // On a TV an answer leads on, nobody wants to pass all others to get to the button.
            question != null && !isTelevision -> question.nextText

            else -> null
        },
        onMain = { result?.onSave?.invoke() ?: question?.onNext?.invoke() },
        onClose = onClose,
        hasChanges = result != null || question?.hasChanges == true,
        isBusy = result?.isSaving == true,
        onBack = result?.onBack ?: question?.onBack?.takeUnless { isFirst },
        progress = question?.let { it.index + 1 to it.count },
        second = question?.takeIf { hasSkip }?.let { FormAction(it.backText, it.onBack) },
        question = LEAVING,
        page = question?.index ?: if (result != null) Int.MAX_VALUE else -1,
        answer = result?.error?.let { { FormProblem(it) } },
    ) {
        when (model) {
            PolicySetupModel.Loading -> {
                LoadingRows(count = 4)
            }

            is PolicySetupModel.Failed -> {
                if (model.isForbidden) {
                    EmptyState("You can't change policies. Ask a server administrator for permission.", Icons.Rounded.Lock)
                } else {
                    ErrorState("Couldn't load the questions. Check your connection.", model.onRetry)
                }
            }

            PolicySetupModel.Unsupported -> {
                Text("Update the server to set up policies.", style = MaterialTheme.typography.bodyLarge)
            }

            is PolicySetupModel.Question -> {
                key(model.index) {
                    PageTitle(model.title, model.text)
                    OptionRows(model.answers, onChoose = { if (isTelevision) model.onNext() })
                }
            }

            is PolicySetupModel.Result -> {
                SetupResult(model)
            }
        }
    }
}

@Composable
private fun PageTitle(
    title: String,
    text: String,
) = Column(Modifier.padding(bottom = Space.m)) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineSmall,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.semantics { heading() },
    )
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = colors.onSurfaceVariant,
        modifier = Modifier.padding(top = Space.xxs),
    )
}

@Composable
private fun SetupResult(model: PolicySetupModel.Result) =
    Column {
        PageTitle(model.title, model.text)
        model.warning?.let { FormProblem(it, Modifier.padding(bottom = Space.m)) }
        Column(
            Modifier
                .fillMaxWidth()
                .scrollsWithKeys()
                .clip(Corners.medium)
                .background(colors.onSurface.copy(alpha = 0.045f))
                .padding(horizontal = Space.m),
        ) {
            model.summary.forEachIndexed { index, sentence ->
                if (index > 0) HorizontalDivider(color = colors.outlineVariant)
                Text(sentence, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(vertical = Space.s))
            }
        }
        val examples = model.examples
        if (examples?.isEmpty() == true) return@Column
        Text(
            text = model.examplesTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = Space.l).semantics { heading() },
        )
        Text(
            text = model.examplesText,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            modifier = Modifier.padding(top = Space.xxs, bottom = Space.xs),
        )
        if (examples == null) {
            LoadingRows(count = 2)
            return@Column
        }
        examples.forEachIndexed { index, example ->
            if (index > 0) HorizontalDivider(color = colors.outlineVariant)
            Column(
                modifier = Modifier.fillMaxWidth().readsWithKeys().padding(vertical = Space.s),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(example.title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
                ReleaseLabels(example.labels)
                example.emptyText?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
            }
        }
    }
