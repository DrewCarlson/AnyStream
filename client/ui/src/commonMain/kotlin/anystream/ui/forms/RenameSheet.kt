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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import anystream.presentation.rename.RenameAction
import anystream.presentation.rename.RenameBrowser
import anystream.presentation.rename.RenamePanel
import anystream.presentation.rename.RenameRow
import anystream.presentation.rename.panel
import anystream.ui.components.BottomSheet
import anystream.ui.components.TextFieldKeys
import anystream.ui.manage.SheetHeader
import anystream.ui.theme.Space
import anystream.ui.theme.colors

@Composable
internal fun RenameSheet(browser: RenameBrowser) {
    val panel = browser.panel()
    browser.run?.let { LaunchedEffect(it.token) { browser.observe(it.token) } }
    key(panel.title, browser.filter.offset, browser.review?.offset) {
        RenameSheet(panel, browser.busy, browser.message, browser::back)
    }
}

@Composable
internal fun RenameSheet(
    panel: RenamePanel,
    busy: Boolean,
    message: String?,
    onBack: () -> Unit,
) {
    BottomSheet(
        onDismiss = onBack,
        header = { SheetHeader(panel.title, message ?: panel.summary, busy) },
        footer = {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = Space.m), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = onBack) { Text(if (busy) "Close" else "Back") }
                panel.footer.forEach { RenameButton(it, busy) }
            }
        },
    ) {
        panel.rows.forEach { row ->
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.l, vertical = Space.xs)) {
                RenameLine(row, busy)
                row.input?.let { field ->
                    TextFieldKeys { keys, readOnly ->
                        OutlinedTextField(
                            value = field.value,
                            onValueChange = field.change,
                            label = { Text(field.label) },
                            modifier = keys.fillMaxWidth(),
                            readOnly = readOnly || busy,
                            singleLine = true,
                        )
                    }
                }
                FlowRow { row.actions.forEach { RenameButton(it, busy) } }
            }
            HorizontalDivider()
        }
    }
}

@Composable
private fun RenameLine(
    row: RenameRow,
    busy: Boolean,
) {
    val checked = row.checked
    val modifier = if (checked == null) Modifier else Modifier.toggleable(checked, !busy, Role.Checkbox) { row.toggle?.invoke() }
    Row(modifier.fillMaxWidth().padding(vertical = Space.xs), verticalAlignment = Alignment.CenterVertically) {
        if (checked != null) Checkbox(checked, onCheckedChange = null, modifier = Modifier.padding(end = Space.m))
        Column(Modifier.weight(1f)) {
            if (row.title.isNotEmpty()) Text(row.title, style = MaterialTheme.typography.titleSmall)
            row.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            row.before?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
            row.after?.let {
                Text(
                    "→ $it",
                    style = MaterialTheme.typography.bodyMedium,
                    fontFamily = FontFamily.Monospace,
                    color = colors.primary,
                )
            }
        }
    }
}

@Composable
private fun RenameButton(
    action: RenameAction,
    busy: Boolean,
) {
    if (action.primary) {
        Button(onClick = action.click, enabled = action.enabled && !busy) { Text(action.label) }
    } else {
        TextButton(onClick = action.click, enabled = action.enabled && !busy) { Text(action.label) }
    }
}
