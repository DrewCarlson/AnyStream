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
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.components.IconButton
import anystream.presentation.settings.pages.FormTable
import anystream.presentation.settings.pages.SettingControl
import anystream.presentation.settings.pages.SettingInput
import anystream.presentation.settings.pages.SettingRow
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Choices as a table. In narrow windows each line is below its title. */
@Composable
internal fun FormTableView(
    table: FormTable,
    rows: List<SettingRow>,
) {
    val byId = rows.associateBy { it.id }

    fun copyFirst() {
        val first = table.lines
            .first()
            .ids
            .map { (byId[it]?.control as? SettingControl.Choice)?.selected }
        table.lines.drop(1).forEach { line ->
            line.ids.zip(first).forEach { (id, value) -> if (value != null) byId[id]?.onEdit?.invoke(SettingInput.Values(value)) }
        }
    }
    Div({ classes("as-form-table") }) {
        Div({
            classes("as-form-line", "is-head")
            // Each field says it itself.
            attr("aria-hidden", "true")
        }) {
            Span()
            table.columns.forEach { Span { Text(it) } }
        }
        table.lines.forEachIndexed { index, line ->
            key(line.title) {
                Div({
                    classes("as-form-line")
                    attr("role", "group")
                    attr("aria-label", line.title)
                }) {
                    Span({ classes("as-setting-label") }) { Text(line.title) }
                    line.ids.forEach { id -> byId[id]?.let { key(id) { Cell(it) } } }
                    if (index == 0) IconButton("bi-copy", table.copyTitle) { copyFirst() }
                    line.ids
                        .mapNotNull(byId::get)
                        .firstOrNull { it.error != null }
                        ?.let { Problem(it.error.orEmpty()) }
                }
            }
        }
    }
}

@Composable
private fun Cell(row: SettingRow) {
    val ids = remember { FieldIds() }
    Div({
        classes("as-setting-control")
        attr(ROW_ID, row.id)
    }) {
        Span({
            classes("visually-hidden")
            id(ids.label)
        }) { Text(row.title) }
        SettingInputField(row, ids, isInForm = true, onOpen = {})
    }
}

@Composable
private fun Problem(text: String) {
    Div({
        classes("as-setting-problem")
        attr("role", "alert")
    }) { Text(text) }
}
