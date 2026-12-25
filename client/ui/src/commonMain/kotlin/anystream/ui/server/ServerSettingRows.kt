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
package anystream.ui.server

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import anystream.models.api.SettingView
import anystream.presentation.server.ServerScreenModel
import anystream.presentation.server.SettingCategory
import anystream.presentation.server.SettingEdit
import anystream.presentation.server.choices
import anystream.presentation.server.hint
import anystream.presentation.server.isSecret
import anystream.presentation.server.label
import anystream.presentation.server.matching
import anystream.presentation.server.text
import anystream.presentation.server.toCategories
import anystream.ui.login.OutlineTextField
import anystream.ui.settings.ChoiceRow
import anystream.ui.settings.ExpandableRow
import anystream.ui.settings.LoadingRows
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.RetryMessage
import anystream.ui.settings.SettingsGroup
import anystream.ui.settings.SettingsMessage
import anystream.ui.settings.ToggleRow
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.takesFocus

private const val MAX_SHOWN_LENGTH = 40

/** Every setting of the server, for everybody who uses it. */
@Composable
internal fun SettingRows(model: ServerScreenModel.Settings) {
    val settings = model.settings
    if (settings == null) {
        SettingsGroup(title = null) {
            if (model.hasFailed) {
                RetryMessage("Couldn't load the settings.", model.onRetry, isFirst = true)
            } else {
                LoadingRows(count = 6)
            }
        }
        return
    }
    if (model.hasFailed) RetryMessage("Couldn't update the settings.", model.onRetry)
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    SearchField(query, onChange = { query = it })
    val search = query.text.trim()
    val found = remember(settings, search) { settings.matching(search).toCategories() }
    if (found.isEmpty()) SettingsMessage("No settings match \"$search\"")
    found.forEach { category ->
        key(category.id) { CategoryGroup(model, category, isSearching = search.isNotEmpty()) }
    }
    model.edit?.let { edit -> key(edit.setting.key) { SettingDialog(edit, isSaving = model.isBusy) } }
}

@Composable
private fun SearchField(
    query: TextFieldValue,
    onChange: (TextFieldValue) -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val keyFocus = LocalKeyFocus.current
    OutlineTextField(
        textFieldValue = query,
        onValueChange = onChange,
        leadingIcon = Icons.Rounded.Search,
        label = "Search settings",
        isError = false,
        readOnly = false,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(
            onSearch = {
                // A remote control continues with the results.
                if (!keyFocus.isShown || !focusManager.moveFocus(FocusDirection.Down)) focusManager.clearFocus()
            },
        ),
        modifier = Modifier.padding(horizontal = Space.m),
        isFirst = true,
    )
}

@Composable
private fun CategoryGroup(
    model: ServerScreenModel.Settings,
    category: SettingCategory,
    isSearching: Boolean,
) {
    var isExpanded by rememberSaveable { mutableStateOf(false) }
    SettingsGroup(category.title) {
        category.basic.forEach { key(it.key) { SettingRow(model, it) } }
        if (category.advanced.isEmpty()) return@SettingsGroup
        // What was searched for must not be hidden.
        if (!isSearching) ExpandableRow("Advanced", isExpanded, onClick = { isExpanded = !isExpanded })
        if (isSearching || isExpanded) category.advanced.forEach { key(it.key) { SettingRow(model, it) } }
    }
}

@Composable
private fun SettingRow(
    model: ServerScreenModel.Settings,
    setting: SettingView,
) {
    val choices = remember(setting) { setting.choices }
    when {
        setting.type == "bool" -> ToggleRow(
            label = setting.label,
            description = setting.hint,
            isChecked = setting.text == "true",
            isEnabled = !model.isBusy,
            onCheckedChange = { model.onChange(setting, it.toString()) },
        )

        choices.isNotEmpty() -> ChoiceRow(
            label = setting.label,
            description = setting.hint,
            options = choices,
            selected = setting.text,
            isEnabled = !model.isBusy,
            onSelect = { if (it != setting.text) model.onChange(setting, it) },
        )

        else -> NavigationRow(
            label = setting.label,
            description = setting.hint,
            value = setting.shownValue,
            onClick = { model.onEdit(setting) },
        )
    }
}

private val SettingView.shownValue: String
    get() = when {
        text.isEmpty() -> "Not set"
        isSecret -> "Set"
        text.length > MAX_SHOWN_LENGTH -> text.take(MAX_SHOWN_LENGTH) + "…"
        else -> text
    }

/** What was entered stays until it could be saved. */
@Composable
private fun SettingDialog(
    edit: SettingEdit,
    isSaving: Boolean,
) {
    val setting = edit.setting
    val isSecret = setting.isSecret
    val current = if (isSecret) "" else setting.text
    var entered by remember { mutableStateOf(TextFieldValue(current, TextRange(current.length))) }
    val field = remember { FocusRequester() }
    val keyFocus = LocalKeyFocus.current
    LaunchedEffect(edit.error, isSaving) {
        // The button that had the focus was disabled.
        if (edit.error != null && !isSaving && keyFocus.isShown) field.requestFocus()
    }
    val canSave = entered.text.trim() != current && !isSaving

    fun save() {
        if (canSave) edit.onSave(entered.text)
    }
    AlertDialog(
        onDismissRequest = edit.onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text(setting.label) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                setting.hint?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                OutlineTextField(
                    textFieldValue = entered,
                    onValueChange = { entered = it },
                    leadingIcon = null,
                    label = if (isSecret && setting.text.isNotEmpty()) "New value" else "Value",
                    isError = edit.error != null,
                    readOnly = isSaving,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = when {
                            isSecret -> KeyboardType.Password
                            setting.type == "int" -> KeyboardType.Number
                            else -> KeyboardType.Text
                        },
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { save() }),
                    visualTransformation = if (isSecret) PasswordVisualTransformation() else VisualTransformation.None,
                    modifier = Modifier.takesFocus().focusRequester(field),
                )
                edit.error?.let { SettingsMessage(it, isError = true) }
                edit.onReset?.let { onReset ->
                    TextButton(onClick = onReset, enabled = !isSaving) { Text("Restore default") }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::save, enabled = canSave) { Text("Save") } },
        dismissButton = { TextButton(onClick = edit.onDismiss) { Text("Cancel") } },
    )
}
