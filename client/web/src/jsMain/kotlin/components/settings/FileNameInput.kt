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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.models.api.SettingOption
import anystream.presentation.server.FileNamePlaceholders
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Code
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.w3c.dom.HTMLTextAreaElement

private const val CUSTOM = "custom"

/** Patterns to choose from, and a field for an own one that starts with what was chosen. */
@Composable
internal fun FileNameInput(
    row: SettingRow,
    ids: FieldIds,
    control: SettingControl.FileName,
) {
    var isCustom by remember { mutableStateOf(control.presets.none { it.value == control.pattern }) }
    var field by remember { mutableStateOf<HTMLTextAreaElement?>(null) }

    fun edit(pattern: String) = row.onEdit(SettingInput.Values(pattern))

    fun insert(token: String) {
        val area = field ?: return
        val start = area.selectionStart ?: area.value.length
        val end = area.selectionEnd ?: start
        // Drawing it again would move the cursor to the end.
        area.value = area.value.replaceRange(start, end, token)
        area.focus()
        area.setSelectionRange(start + token.length, start + token.length)
        edit(area.value)
    }
    Div({ classes("as-name-patterns") }) {
        if (control.presets.isNotEmpty()) {
            OptionList(
                row = row,
                ids = ids,
                options = control.presets + SettingOption(CUSTOM, "Custom"),
                selected = if (isCustom) CUSTOM else control.pattern,
                examples = control.example
                    ?.takeUnless { isCustom }
                    ?.let { mapOf(control.pattern to it) }
                    .orEmpty(),
                isMono = true,
            ) { chosen ->
                isCustom = chosen == CUSTOM
                if (chosen != CUSTOM) edit(chosen)
            }
        }
        if (isCustom) {
            TextArea(control.pattern) {
                classes("form-control", "as-pattern-field")
                attr("rows", "1")
                hasNoWords()
                describe(row, ids)
                if (control.error != null) attr("aria-invalid", "true")
                ref {
                    field = it
                    onDispose { field = null }
                }
                onInput { edit(it.value.replace("\n", "")) }
                onKeyDown { event ->
                    // Names have one line, and Enter saves as in every other field.
                    if (event.key == "Enter") {
                        event.preventDefault()
                        field?.form?.asDynamic()?.requestSubmit()
                    }
                }
            }
            Div({ attr("aria-live", "polite") }) {
                val example = control.example
                val error = control.error
                if (error != null) {
                    Div({ classes("as-setting-problem") }) { Text(error) }
                } else if (example != null) {
                    Div({ classes("as-setting-hint") }) { Text("Example") }
                    Code({ classes("as-example") }) { Text(example) }
                }
            }
            Placeholders(control.placeholders, ::insert)
        }
    }
}

/** The usual ones first, as there are many. */
@Composable
private fun Placeholders(
    groups: List<FileNamePlaceholders>,
    onInsert: (token: String) -> Unit,
) {
    var isAllShown by remember { mutableStateOf(false) }
    val shown = if (isAllShown) groups else groups.take(1)
    shown.forEach { group ->
        Div({ classes("as-setting-hint", "as-placeholder-group") }) { Text(group.label) }
        Div({
            classes("as-chips")
            attr("role", "group")
            attr("aria-label", group.label)
        }) {
            group.placeholders.forEach { placeholder ->
                val name = placeholder.token.trim('{', '}')
                Button({
                    classes("as-chip")
                    attr("type", "button")
                    title(placeholder.meaning)
                    attr("aria-label", "Insert $name, ${placeholder.meaning}")
                    onClick { onInsert(placeholder.token) }
                }) { Text(name) }
            }
        }
    }
    if (shown.size < groups.size) {
        Button({
            classes("as-chip-action")
            attr("type", "button")
            onClick { isAllShown = true }
        }) { Text("Show all placeholders") }
    }
}
