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
package anystream.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import anystream.LocalAnyStreamClient
import anystream.components.CardLink
import anystream.components.YourLists
import anystream.components.activity.BiIcon
import anystream.models.Permission
import anystream.util.bootstrapIcon
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.Li
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.Ul

/** All libraries and lists, for links that don't lead to one of them. */
@Composable
fun LibrariesPage() {
    val client = LocalAnyStreamClient.current
    val libraries by client.library.libraries.collectAsState()
    val permissions by remember(client) { client.user.permissions }.collectAsState(client.user.userPermissions())
    val canView = Permission.check(Permission.ViewCollection, permissions.orEmpty())
    ListPage("Library") {
        if (canView && libraries.isNotEmpty()) {
            Tiles("Libraries") {
                libraries.forEach { library ->
                    key(library.id) { Tile(library.name, library.mediaKind.bootstrapIcon, "/library/${library.id}") }
                }
            }
        }
        Div({ classes("as-section-header") }) { H2 { Text("Your lists") } }
        Tiles("Your lists") {
            YourLists(canView) { list, badge -> Tile(list.title, list.icon, list.address, badge) }
        }
    }
}

@Composable
private fun Tiles(
    label: String,
    content: @Composable () -> Unit,
) {
    Ul({
        classes("list-unstyled", "as-library-tiles")
        attr("aria-label", label)
    }) { content() }
}

@Composable
private fun Tile(
    title: String,
    icon: String,
    address: String,
    badge: String? = null,
) {
    Li {
        CardLink(address, {
            if (badge != null) attr("aria-label", "$title, $badge new")
        }) {
            BiIcon(icon)
            Span { Text(title) }
            if (badge != null) Span({ classes("badge", "text-bg-primary") }) { Text(badge) }
        }
    }
}
