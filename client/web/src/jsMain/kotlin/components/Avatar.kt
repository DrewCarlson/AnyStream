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
import anystream.models.AvatarColor
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Text

internal val AvatarColor.css: String get() = "#" + rgb.toString(16).padStart(6, '0')

@Composable
fun Avatar(
    displayName: String?,
    size: Int = 32,
    color: AvatarColor? = null,
) {
    val initial = displayName
        ?.trim()
        ?.firstOrNull()
        ?.uppercaseChar()
        ?.toString()
        .orEmpty()
    val background = color?.css ?: "var(--bs-primary)"
    Div({
        // The name is next to it.
        attr("aria-hidden", "true")
        classes("d-flex", "align-items-center", "justify-content-center", "flex-shrink-0")
        style {
            width(size.px)
            height(size.px)
            borderRadius(50.percent)
            color(Color.white)
            fontSize((size * 0.45).px)
            fontWeight(600)
            property("user-select", "none")
            property(
                "background",
                "radial-gradient(circle at 30% 25%, " +
                    "color-mix(in oklab, $background 70%, white) 0%, " +
                    "$background 60%, " +
                    "color-mix(in oklab, $background 80%, black) 100%)",
            )
            property(
                "box-shadow",
                "inset 0 0 0 1px rgba(255,255,255,0.08), 0 1px 2px rgba(0,0,0,0.3)",
            )
        }
    }) {
        Text(initial)
    }
}
