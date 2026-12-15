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
package anystream.components

import androidx.compose.runtime.Composable
import anystream.components.activity.BiIcon
import anystream.models.MetadataId
import anystream.state.Selection
import kotlinx.browser.document
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div

/** The entry in the menu of a card that starts the selection. */
internal fun Selection.menuItem(id: MetadataId): ContextMenuItem =
    ContextMenuItem.action("Select", icon = "bi-check2-square") { toggle(id) }

/**
 * Makes one button of [card] while titles are selected, so that its links and buttons don't get in the way.
 *
 * @param order the titles of the screen, for a click with the shift key.
 */
@Composable
internal fun SelectableCard(
    id: MetadataId,
    title: String,
    selection: Selection,
    order: () -> List<MetadataId>,
    card: @Composable () -> Unit,
) {
    Div({ classes("as-selectable") }) {
        Div({ if (selection.isActive) attr("inert", "") }) { card() }
        if (selection.isActive) {
            val isSelected = id in selection.ids
            Button({
                classes("as-selectable-button")
                if (isSelected) classes("selected")
                attr("type", "button")
                attr("role", "checkbox")
                attr("aria-checked", isSelected.toString())
                attr("aria-label", title)
                // Otherwise the shift key selects the text of the page.
                onMouseDown { if (it.shiftKey) it.preventDefault() }
                onClick { if (it.shiftKey) selection.selectTo(id, order()) else selection.toggle(id) }
                ref { button ->
                    // The card can't keep the focus after "Select" in its menu.
                    if (button.parentElement?.contains(document.activeElement) == true) button.focus()
                    onDispose { }
                }
            }) { BiIcon(if (isSelected) "bi-check-circle-fill" else "bi-circle") }
        }
    }
}
