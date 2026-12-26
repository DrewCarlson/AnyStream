/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.problem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import anystream.models.ProblemType
import anystream.models.api.MAX_PROBLEM_TEXT_LENGTH
import anystream.presentation.problem.ProblemFormModel
import anystream.presentation.problem.label
import anystream.ui.login.OutlineTextField
import anystream.ui.theme.Corners
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.scrollsVertically
import anystream.ui.util.takesFocus

private const val TEXT_LABEL = "What's wrong?"

/** Lets the user report what is wrong with a title or file. */
@Composable
internal fun ProblemDialog(model: ProblemFormModel) {
    AlertDialog(
        onDismissRequest = model.onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text(if (model.isSent) "Problem reported" else "Report a problem") },
        text = {
            if (model.isSent) {
                Text("You'll find the answer in your profile under Problem reports.")
            } else {
                ProblemFields(model)
            }
        },
        confirmButton = {
            if (model.isSent) {
                TextButton(onClick = model.onDismiss, modifier = Modifier.takesFocus()) { Text("Close") }
            } else {
                TextButton(onClick = model.onSend, enabled = model.canSend) { Text(if (model.isSending) "Sending…" else "Send") }
            }
        },
        dismissButton = {
            if (!model.isSent) TextButton(onClick = model.onDismiss) { Text("Cancel") }
        },
    )
}

@Composable
private fun ProblemFields(model: ProblemFormModel) {
    Column(Modifier.scrollsVertically()) {
        Column(Modifier.selectableGroup()) {
            ProblemType.entries.forEach { type ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .takesFocus(type == ProblemType.entries.first())
                        .focusShape(Corners.small)
                        .selectable(selected = type == model.type, role = Role.RadioButton) { model.onTypeChanged(type) }
                        .heightIn(min = 48.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = type == model.type, onClick = null)
                    Text(type.label, style = MaterialTheme.typography.bodyLarge)
                }
            }
        }
        ProblemTextField(model)
        model.error?.let { error ->
            Text(
                text = error,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(top = 8.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}

@Composable
private fun ProblemTextField(model: ProblemFormModel) {
    var value by remember { mutableStateOf(TextFieldValue(model.text)) }
    val onValueChange = { changed: TextFieldValue ->
        if (changed.text.length <= MAX_PROBLEM_TEXT_LENGTH) {
            value = changed
            model.onTextChanged(changed.text)
        }
    }
    val modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
    if (LocalKeyFocus.current.isTelevision) {
        // The arrows of a remote control have to get past it.
        OutlineTextField(
            textFieldValue = value,
            onValueChange = onValueChange,
            leadingIcon = null,
            label = TEXT_LABEL,
            isError = false,
            readOnly = model.isSending,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            modifier = modifier,
        )
    } else {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(TEXT_LABEL) },
            readOnly = model.isSending,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            minLines = 2,
            maxLines = 5,
            modifier = modifier,
        )
    }
}
