/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import androidx.compose.runtime.getValue
import anystream.components.activity.BiIcon
import app.softwork.routingcompose.Router
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Nav
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

/** What is needed most often on a phone, the rest is in the menu. */
@Composable
internal fun TabBar(navigation: MobileNavigationState) {
    Nav({
        classes("as-tabbar")
        attr("aria-label", "Shortcuts")
        if (navigation.open) attr("inert", "")
    }) {
        TabLink("Home", "/home", "bi-house", "bi-house-fill")
        TabLink("Search", "/search", "bi-search")
        Button({
            classes("as-tabbar-item")
            type(ButtonType.Button)
            attr("aria-controls", "primary-navigation")
            attr("aria-expanded", navigation.open.toString())
            onClick { navigation.open = true }
        }) {
            BiIcon("bi-list")
            Span { Text("Menu") }
        }
    }
}

@Composable
private fun TabLink(
    label: String,
    path: String,
    icon: String,
    selectedIcon: String = icon,
) {
    val currentPath by Router.current.getPath("/")
    val isActive = isOnPage(currentPath, path)
    CardLink(path, {
        classes("as-tabbar-item")
        if (isActive) {
            classes("active")
            attr("aria-current", "page")
        }
    }) {
        BiIcon(if (isActive) selectedIcon else icon)
        Span { Text(label) }
    }
}
