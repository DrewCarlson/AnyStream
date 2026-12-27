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
package anystream.ui.components

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import anystream.ui.forms.QuestionDialog
import anystream.ui.util.arrowKeys
import anystream.ui.util.takesFocus

/**
 * @param text what is lost, and what stays.
 * @param verb what to call it, when nothing is deleted.
 */
@Composable
internal fun DeleteDialog(
    name: String,
    text: String,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
    verb: String = "Delete",
) {
    QuestionDialog(
        title = "$verb $name?",
        text = text,
        confirm = verb,
        onDismiss = onDismiss,
        onConfirm = {
            onDismiss()
            onDelete()
        },
    )
}
