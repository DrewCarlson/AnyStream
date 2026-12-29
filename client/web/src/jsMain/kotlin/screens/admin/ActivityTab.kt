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
package anystream.screens.admin

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import js.objects.unsafeJso
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text

@Composable
fun ActivityTab(
    key: String,
    label: String,
    count: Int?,
    current: String,
    accent: Boolean = false,
    onClick: () -> Unit,
) {
    Button({
        classes("as-activity-tab")
        if (current == key) classes("active")
        onClick { onClick() }
    }) {
        if (current == key) {
            DisposableEffect(Unit) {
                // On narrow pages the row scrolls.
                scopeElement.asDynamic().scrollIntoView(
                    unsafeJso<dynamic> {
                        this.block = "nearest"
                        this.inline = "nearest"
                    },
                )
                onDispose {}
            }
        }
        Text(label)
        if (count != null) Span({ classes("as-activity-tab-count") }) { Text(count.toString()) }
        if (accent && current != key) {
            Span({ classes("as-activity-tab-accent-dot") })
        }
    }
}
