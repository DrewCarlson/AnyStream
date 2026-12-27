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
import androidx.compose.web.events.SyntheticMouseEvent
import anystream.components.activity.BiIcon
import anystream.util.tooltip
import org.jetbrains.compose.web.attributes.AttrsScope
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.w3c.dom.HTMLButtonElement
import org.w3c.dom.HTMLElement

/**
 * A round button with [label] as its tooltip and name. The label says what pressing does ("Remove from watchlist"),
 * the filled [icon] and [isActive] show the state. [attrs] can't use `ref`, which belongs to the tooltip.
 */
@Composable
internal fun IconButton(
    icon: String,
    label: String,
    isActive: Boolean = false,
    isEnabled: Boolean = true,
    tooltipPlacement: String = "top",
    tooltip: String? = null,
    attrs: AttrsScope<HTMLButtonElement>.() -> Unit = {},
    onClick: (SyntheticMouseEvent) -> Unit,
) {
    Button({
        classes("as-iconbtn")
        if (isActive) classes("active")
        type(ButtonType.Button)
        if (!isEnabled) disabled()
        tooltip(label, tooltipPlacement, tooltip)
        onClick { onClick(it) }
        attrs()
    }) { BiIcon(icon) }
}

/**
 * Everything that isn't important enough for a button of its own. Each group is separated from the next one, what
 * deletes or is only for administrators belongs into the last. Shows nothing without entries.
 */
@Composable
internal fun OverflowMenu(
    groups: List<List<ContextMenuItem>>,
    label: String = "More",
    icon: String = "bi-three-dots",
    isActive: Boolean = false,
    tooltip: String? = null,
) {
    val items = groups.joinGroups()
    if (items.isEmpty()) return
    val menu = rememberContextMenuState()
    IconButton(
        icon = icon,
        label = label,
        isActive = isActive,
        tooltip = tooltip,
        attrs = {
            attr("aria-haspopup", "menu")
            attr("aria-expanded", menu.isOpen.toString())
        },
    ) { event ->
        if (menu.isOpen) menu.close() else menu.openFrom(event.currentTarget as HTMLElement, items)
    }
    menu.Render()
}
