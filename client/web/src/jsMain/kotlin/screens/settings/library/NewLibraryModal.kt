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

import androidx.compose.runtime.*
import anystream.models.MediaKind
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.css.*
import org.jetbrains.compose.web.dom.*

/**
 * UI for creating a new library. The server does not yet expose a create-library
 * endpoint (see LibraryApiClient), so the Create action is intentionally disabled
 * and annotated in the footer.
 */
@Composable
fun NewLibraryModal(onClose: () -> Unit) {
    var kind by remember { mutableStateOf(MediaKind.MOVIE) }
    var name by remember { mutableStateOf("") }
    val folders = remember { mutableStateListOf<String>() }
    var pickerOpen by remember { mutableStateOf(false) }

    val typeInfo = libraryTypeOf(kind)

    LibraryModal(
        title = "New library",
        subtitle = "Pick a type, name it, then add folders.",
        onClose = onClose,
        icon = { LibraryTypeBadge(kind, size = 40) },
        footer = {
            Span({
                classes("as-footer-note")
            }) { Text("Library creation is not available yet.") }
            SecondaryButton("Cancel") { onClose() }
            PrimaryButton("Create library", enabled = false) { /* TODO: unimplemented */ }
        },
    ) {
        SectionLabel("Library type")
        TypePickerGrid(selected = kind, onSelect = { kind = it })

        SectionLabel("Name (optional)", topMargin = 22)
        Input(InputType.Text) {
            value(name)
            placeholder(typeInfo.label)
            classes("as-text-input")
            onInput { name = it.value }
        }

        Div({
            classes("d-flex", "align-items-center", "justify-content-between")
            style {
                marginTop(22.px)
                marginBottom(10.px)
            }
        }) {
            SectionLabelInline("Folders")
            AddFolderButton { pickerOpen = true }
        }
        FolderListPanel(
            folders = folders,
            emptyMessage = "At least one folder is required.",
            onRemove = { folders.remove(it) },
        )
    }

    if (pickerOpen) {
        LibraryFolderPicker(
            title = "Add folder to new library",
            excluded = folders,
            onCancel = { pickerOpen = false },
            onSelect = {
                if (it !in folders) folders.add(it)
                pickerOpen = false
            },
        )
    }
}

@Composable
private fun TypePickerGrid(
    selected: MediaKind,
    onSelect: (MediaKind) -> Unit,
) {
    Div({
        classes("as-type-grid")
    }) {
        LIBRARY_TYPES.forEach { type ->
            val active = type.kind == selected
            Button(attrs = {
                classes("as-type-option")
                if (active) classes("active")
                if (!type.supported) classes("unsupported")
                if (type.supported) {
                    onClick { onSelect(type.kind) }
                } else {
                    disabled()
                    title("Not yet supported by the server")
                }
                style {
                    if (active) {
                        property("border-color", type.tone)
                        background("color-mix(in oklab, ${type.tone} 12%, transparent)")
                    }
                }
            }) {
                LibraryTypeBadge(type.kind, size = 32)
                Div({ classes("flex-grow-1", "text-start") }) {
                    Div({
                        style {
                            fontSize(13.px)
                            fontWeight(if (active) 600 else 500)
                        }
                    }) { Text(type.label) }
                    if (!type.supported) {
                        Div({
                            style {
                                fontSize(10.px)
                                opacity(0.55)
                                marginTop(2.px)
                            }
                        }) { Text("Coming soon") }
                    }
                }
            }
        }
    }
}
