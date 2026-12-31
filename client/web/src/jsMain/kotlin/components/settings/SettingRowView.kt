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
import androidx.compose.runtime.remember
import anystream.components.CardLink
import anystream.components.activity.BiIcon
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingRow
import org.jetbrains.compose.web.attributes.ATarget
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.target
import org.jetbrains.compose.web.dom.A
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** The id of a line that warns about what is entered above it. */
private const val NOT_ENCRYPTED = "not-encrypted"

/** Too large to stand beside the name. */
private fun SettingRow.isStacked(isInForm: Boolean): Boolean =
    when (val control = control) {
        is SettingControl.Choice -> control.examples.isNotEmpty() || control.people.isNotEmpty()
        is SettingControl.Choices -> isInForm && !control.isSearchable
        is SettingControl.Entries -> isInForm
        is SettingControl.FileName -> true
        else -> false
    }

/**
 * A setting, or a field of a form.
 *
 * @param isInForm nothing is saved before the form is.
 * @param onOpen for a list or folder that needs more space, see [ValueEditor].
 */
@Composable
internal fun SettingRowView(
    row: SettingRow,
    isInForm: Boolean = false,
    onOpen: () -> Unit,
) {
    val ids = remember { FieldIds() }
    val control = row.control
    val attrs: AttrsScope<*>.() -> Unit = {
        classes("as-setting-row")
        if (row.isStacked(isInForm)) classes("is-stacked")
        attr(ROW_ID, row.id)
    }
    if (row.id == NOT_ENCRYPTED && control is SettingControl.Info) {
        Div({ attr(ROW_ID, row.id) }) { Alert(control.text) }
        return
    }
    when (control) {
        // Pressing the text works, too.
        is SettingControl.Switch -> Label(attrs = { attrs() }) { RowContent(row, ids, isInForm, onOpen) }

        is SettingControl.Link -> LinkRow(control.address, attrs) {
            RowText(row, ids, isInForm)
            BiIcon("bi-chevron-right", listOf("as-row-chevron"))
        }

        SettingControl.Action -> Button({
            attrs()
            attr("type", "button")
            if (!row.isEnabled) disabled()
            if (row.isSaving) attr("aria-busy", "true")
            onClick { row.onRun() }
        }) {
            RowText(row, ids, isInForm)
            if (row.isSaving) Span({ classes("spinner-border", "spinner-border-sm") })
        }

        else -> Div({ attrs() }) { RowContent(row, ids, isInForm, onOpen) }
    }
}

@Composable
private fun LinkRow(
    address: String,
    attrs: AttrsScope<*>.() -> Unit,
    content: @Composable () -> Unit,
) {
    if (address.startsWith("/")) {
        CardLink(address, { attrs() }) { content() }
    } else {
        A(address, {
            attrs()
            target(ATarget.Blank)
            attr("rel", "noopener")
        }) { content() }
    }
}

@Composable
private fun RowContent(
    row: SettingRow,
    ids: FieldIds,
    isInForm: Boolean,
    onOpen: () -> Unit,
) {
    RowText(row, ids, isInForm)
    Div({ classes("as-setting-control") }) { SettingInputField(row, ids, isInForm, onOpen) }
}

@Composable
private fun RowText(
    row: SettingRow,
    ids: FieldIds,
    isInForm: Boolean,
) {
    Div({ classes("as-setting-text") }) {
        Div({
            classes("as-setting-label")
            id(ids.label)
        }) { Text(row.title) }
        Div({ id(ids.help) }) {
            row.help?.let { Hint(it) }
            row.range?.let { Hint(it) }
            row.note?.let { Hint(it, "as-text-warning") }
            if (row.needsRestart) Hint("Applies after a restart of the server", "as-text-warning", "as-restart-hint")
            row.lockedBy?.let { reason ->
                Div({ classes("as-setting-hint") }) {
                    BiIcon("bi-lock", listOf("as-hint-icon"))
                    Text(reason)
                }
            }
            if (row.control is SettingControl.Unsupported) Hint("Update the app to change this")
        }
        val default = row.default
        if (default != null && !isInForm) {
            Button({
                classes("as-setting-default")
                attr("type", "button")
                attr("aria-label", "Restore the default of ${row.title}: $default")
                if (!row.isEnabled) disabled()
                onClick { row.onRestore() }
            }) {
                BiIcon("bi-arrow-counterclockwise")
                Text("Default: $default")
            }
        }
        row.error?.let { error ->
            Div({
                classes("as-setting-problem")
                id(ids.error)
                attr("role", "alert")
            }) { Text(error) }
        }
    }
}

@Composable
private fun Hint(
    text: String,
    vararg classes: String,
) {
    Div({ classes("as-setting-hint", *classes) }) { Text(text) }
}
