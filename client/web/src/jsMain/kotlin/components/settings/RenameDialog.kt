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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import anystream.components.DialogFrame
import anystream.presentation.rename.RenameAction
import anystream.presentation.rename.RenameBrowser
import anystream.presentation.rename.RenameRow
import anystream.presentation.rename.panel
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

@Composable
internal fun RenameDialog(browser: RenameBrowser) {
    val panel = browser.panel()
    browser.run?.let { LaunchedEffect(it.token) { browser.observe(it.token) } }
    DialogFrame(panel.title, browser::back, attrs = { classes("as-form-dialog", "as-renames") }) {
        Div({ classes("as-form") }) {
            Div({ classes("as-form-header") }) {
                H2({
                    tabIndex(-1)
                    attr("autofocus", "")
                }) { Text(panel.title) }
                panel.summary?.let { P({ classes("as-setting-hint") }) { Text(it) } }
                if (browser.busy) P({ attr("role", "status") }) { Text("Working…") }
                browser.message?.let { P({ attr("role", "status") }) { Text(it) } }
            }
            key(panel.title, browser.filter.offset, browser.review?.offset) {
                Div({ classes("as-form-body") }) {
                    panel.rows.forEach { RenameLine(it, browser.busy) }
                }
            }
            Div({ classes("as-form-footer") }) {
                FooterButton(if (browser.busy) "Close" else "Back", onClick = browser::back)
                Span({ classes("as-form-space") })
                panel.footer.forEach { RenameButton(it, browser.busy) }
            }
        }
    }
}

@Composable
private fun RenameLine(
    row: RenameRow,
    busy: Boolean,
) {
    Div({ classes("as-setting-row") }) {
        if (row.checked != null) {
            Button({
                classes("as-btn-secondary")
                attr("role", "checkbox")
                attr("aria-checked", row.checked.toString())
                attr("aria-label", row.before ?: row.title)
                if (busy) disabled()
                onClick { row.toggle?.invoke() }
            }) { Span({ classes("bi", if (row.checked == true) "bi-check-square-fill" else "bi-square") }) }
        }
        Div({ classes("as-setting-text") }) {
            if (row.title.isNotBlank()) Div({ classes("as-setting-label") }) { Text(row.title) }
            row.detail?.let { Div({ classes("as-setting-hint") }) { Text(it) } }
            row.before?.let { Div({ classes("as-setting-value", "is-mono") }) { Text(it) } }
            row.after?.let { Div({ classes("is-mono", "as-rename-target") }) { Text("→ $it") } }
            row.input?.let { field ->
                Input(InputType.Text) {
                    classes("form-control")
                    attr("aria-label", field.label)
                    placeholder(field.label)
                    value(field.value)
                    if (busy) disabled()
                    onInput { field.change(it.value) }
                }
            }
        }
        if (row.actions.isNotEmpty()) {
            Div({ classes("as-rename-actions") }) {
                row.actions.forEach { RenameButton(it, busy) }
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
        SubmitButton(action.label, action.enabled && !busy, action.click)
    } else {
        FooterButton(action.label, action.enabled && !busy, onClick = action.click)
    }
}
