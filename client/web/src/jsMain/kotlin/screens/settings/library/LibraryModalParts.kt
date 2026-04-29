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
            fontSize(11.px)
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
            fontSize(11.px)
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

@Composable
fun FolderListPanel(
    folders: List<String>,
    emptyMessage: String,
    onRemove: (String) -> Unit,
) {
    Div({
        classes("border", "rounded-3", "overflow-hidden")
        style { minHeight(60.px) }
    }) {
        if (folders.isEmpty()) {
            Div({
                classes("text-center")
                style {
                    padding(24.px)
                    fontSize(13.px)
                    opacity(0.55)
                }
            }) { Text(emptyMessage) }
        } else {
            folders.forEachIndexed { index, path ->
                FolderListRow(
                    path = path,
                    showDivider = index < folders.size - 1,
                    onRemove = { onRemove(path) },
                )
            }
        }
    }
}

@Composable
private fun FolderListRow(
    path: String,
    showDivider: Boolean,
    onRemove: () -> Unit,
) {
    Div({
        classes("d-flex", "align-items-center")
        if (showDivider) classes("border-bottom")
        style {
            padding(11.px, 16.px)
            gap(14.px)
        }
    }) {
        I({
            classes("bi", "bi-folder")
            style { opacity(0.55) }
        })
        Div({
            classes("flex-grow-1")
            style {
                fontSize(12.px)
                fontFamily("var(--bs-font-monospace)")
                property("word-break", "break-all")
            }
        }) { Text(path) }
        A(attrs = {
            classes("as-iconbtn")
            title("Remove")
            onClick { onRemove() }
        }) { I({ classes("bi", "bi-trash") }) }
    }
}
