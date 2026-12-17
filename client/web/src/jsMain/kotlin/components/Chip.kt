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
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** Something chosen, like a filter, that goes away when it is pressed. Several belong into [Chips]. */
@Composable
internal fun RemovableChip(
    label: String,
    removeLabel: String = "Remove $label",
    onRemove: () -> Unit,
) {
    Button({
        classes("as-chip")
        type(ButtonType.Button)
        attr("aria-label", removeLabel)
        onClick { onRemove() }
    }) {
        Span { Text(label) }
        BiIcon("bi-x-lg")
    }
}

/** One of a few choices, which belong into [Chips]. */
@Composable
internal fun ChoiceChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    Button({
        classes("as-chip")
        type(ButtonType.Button)
        attr("aria-pressed", isSelected.toString())
        onClick { onClick() }
    }) { Span { Text(label) } }
}

/** A line of chips that wraps. [label] is read before them ("Active filters"). */
@Composable
internal fun Chips(
    label: String,
    content: @Composable () -> Unit,
) {
    Div({
        classes("as-chips")
        attr("role", "group")
        attr("aria-label", label)
    }) { content() }
}
