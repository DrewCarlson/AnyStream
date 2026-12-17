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
package anystream.screens.settings.library

import androidx.compose.runtime.Composable
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

@Composable
fun SectionLabel(
    text: String,
    topMargin: Int = 0,
) {
    Div({
        classes("text-uppercase", "fw-bold")
        style {
            fontSize(12.px)
            letterSpacing(1.px)
            opacity(0.55)
            if (topMargin > 0) marginTop(topMargin.px)
            marginBottom(10.px)
        }
    }) { Text(text) }
}

@Composable
fun SectionLabelInline(text: String) {
    Span({
        classes("text-uppercase", "fw-bold")
        style {
            fontSize(12.px)
            letterSpacing(1.px)
            opacity(0.55)
        }
    }) { Text(text) }
}

@Composable
fun AddFolderButton(onClick: () -> Unit) {
    Button(attrs = {
        classes("as-btn-ghost", "d-inline-flex", "align-items-center")
        style { gap(6.px) }
        onClick { onClick() }
    }) {
        I({ classes("bi", "bi-plus-lg") })
        Text("Add folder")
    }
}
