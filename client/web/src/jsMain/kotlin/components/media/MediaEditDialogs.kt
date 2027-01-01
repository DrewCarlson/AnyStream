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
package anystream.components.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.ContextMenuItem
import anystream.components.Dialog
import anystream.components.DialogError
import anystream.components.DialogFrame
import anystream.components.settings.RenameDialog
import anystream.models.api.MediaField
import anystream.presentation.manage.ArtworkModel
import anystream.presentation.manage.ArtworkSection
import anystream.presentation.manage.EditDetailsModel
import anystream.presentation.manage.EditFieldModel
import anystream.presentation.manage.ManagedTitle
import anystream.presentation.manage.ManagementAction
import anystream.presentation.manage.ManagementModel
import anystream.presentation.manage.isRequired
import anystream.screens.CancelButton
import kotlinx.browser.document
import kotlinx.coroutines.await
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.InputType
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.placeholder
import org.jetbrains.compose.web.attributes.rows
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.H2
import org.jetbrains.compose.web.dom.H3
import org.jetbrains.compose.web.dom.Img
import org.jetbrains.compose.web.dom.Input
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.P
import org.jetbrains.compose.web.dom.Section
import org.jetbrains.compose.web.dom.Span
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.khronos.webgl.ArrayBuffer
import org.khronos.webgl.Int8Array
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.files.Blob
import org.w3c.files.File
import kotlin.js.Date
import kotlin.js.Promise

/** What was opened from the menu of a title. */
@Composable
internal fun ManagementDialogs(model: ManagementModel) {
    model.editing?.let { EditDetailsDialog(it) }
    model.rename?.let { RenameDialog(it) }
    model.matching?.let { MatchDialog(it) }
    model.artwork?.let { ArtworkDialog(it) }
}

/** Empty for those who can't change the library. */
internal fun ManagementModel.menuItems(title: ManagedTitle): List<ContextMenuItem> =
    actionsFor(title.type).map { ContextMenuItem.action(it.label, icon = it.icon) { onAction(title, it) } }

private val ManagementAction.icon: String
    get() = when (this) {
        ManagementAction.EDIT -> "bi-pencil"
        ManagementAction.RENAME -> "bi-folder"
        ManagementAction.ARTWORK -> "bi-image"
        ManagementAction.MATCH -> "bi-search"
        ManagementAction.REFRESH -> "bi-arrow-repeat"
    }

/** Lets the user correct the details of a title. */
@Composable
internal fun EditDetailsDialog(model: EditDetailsModel) {
    Dialog("Edit details", model.onDismiss) {
        if (model.fields == null && model.error == null) MediaLoading("Loading details")
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                model.onSave()
            }
        }) {
            model.fields?.forEach { EditField(it) }
            model.error?.let { DialogError(it) }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(model.onDismiss)
                if (model.fields != null) {
                    Button({
                        classes("as-btn-primary")
                        type(ButtonType.Submit)
                        if (model.isSaving) attr("aria-disabled", "true")
                    }) { Text(if (model.isSaving) "Saving…" else "Save") }
                }
            }
        }
    }
}

@Composable
private fun EditField(model: EditFieldModel) {
    val field = model.field
    val inputId = "edit-${field.name}"
    val noteId = "$inputId-note"
    Div({ classes("as-edit-field") }) {
        Label(null, { classes("as-dialog-field") }) {
            Text(model.label)
            if (field == MediaField.OVERVIEW) {
                TextArea(model.text) {
                    id(inputId)
                    classes("form-control")
                    rows(5)
                    maxLength(field.maxLength)
                    if (model.isLocked) attr("aria-describedby", noteId)
                    onInput { model.onChange(it.value) }
                }
            } else {
                Input(if (field == MediaField.RELEASE_DATE) InputType.Date else InputType.Text) {
                    id(inputId)
                    classes("form-control")
                    value(model.text)
                    if (field.isRequired) {
                        attr("required", "")
                        attr("pattern", ".*\\S.*")
                        attr("title", "The ${model.label.lowercase()} can't be empty")
                    }
                    if (field != MediaField.RELEASE_DATE) maxLength(field.maxLength)
                    model.hint?.let { placeholder(it) }
                    if (model.isLocked) attr("aria-describedby", noteId)
                    onInput { model.onChange(it.value) }
                }
            }
        }
        if (model.isLocked) {
            Div({ classes("as-edit-note") }) {
                Span({ id(noteId) }) { Text("Edited by you. Metadata updates won't change it.") }
                Button({
                    classes("as-btn-secondary")
                    type(ButtonType.Button)
                    attr("aria-label", "Undo edit of ${model.label}")
                    onClick {
                        model.onUndo()
                        // The button goes away.
                        (document.getElementById(inputId) as? HTMLElement)?.focus()
                    }
                }) { Text("Undo edit") }
            }
        }
    }
}

/** Lets the user choose or upload the pictures of a title. */
@Composable
internal fun ArtworkDialog(model: ArtworkModel) {
    ArtworkFrame(model.onDismiss) {
        if (model.sections == null && model.message == null) MediaLoading("Loading artwork")
        model.sections?.forEach { ArtworkOptions(it, model.isBusy) }
        P({
            classes("as-artwork-status")
            attr("role", "status")
        }) { (model.message ?: "Saving…".takeIf { model.isBusy })?.let { Text(it) } }
        Div({ classes("as-dialog-actions") }) {
            model.onRetry?.let { onRetry ->
                Button({
                    classes("as-btn-secondary")
                    onClick { onRetry() }
                }) { Text("Try again") }
            }
            Button({
                classes("as-btn-secondary")
                onClick { model.onDismiss() }
            }) { Text("Close") }
        }
    }
}

/** Wider than other dialogs, since there can be many pictures. */
@Composable
private fun ArtworkFrame(
    onClose: () -> Unit,
    content: @Composable () -> Unit,
) {
    val title = "Change artwork"
    DialogFrame(title, onClose, { classes("as-artwork-dialog") }) {
        Div({ classes("as-dialog-content") }) {
            H2 { Text(title) }
            content()
        }
    }
}

@Composable
private fun ArtworkOptions(
    section: ArtworkSection,
    isBusy: Boolean,
) {
    val name = section.name
    val shape = when {
        section.ratio == 1f -> "is-square"
        section.ratio > 1f -> "is-backdrop"
        else -> "is-poster"
    }
    var input by remember { mutableStateOf<HTMLInputElement?>(null) }
    Section({
        classes("as-artwork-section")
        attr("aria-label", name)
        attr("aria-busy", isBusy.toString())
    }) {
        H3 { Text(name) }
        if (section.options.isEmpty()) P({ classes("as-media-muted") }) { Text("No artwork yet") }
        Div({ classes("as-artwork-options", shape) }) {
            section.options.forEachIndexed { index, option ->
                Button({
                    classes("as-artwork-option")
                    attr("aria-pressed", option.isShown.toString())
                    val label = listOf("$name ${index + 1} of ${section.options.size}", option.originLabel) + option.details
                    attr("aria-label", label.joinToString())
                    onClick { option.onChoose() }
                }) {
                    Img(option.url, "") {
                        attr("loading", "lazy")
                        // The provider doesn't have to know where the server is.
                        attr("referrerpolicy", "no-referrer")
                    }
                    Span { Text(option.caption) }
                    option.credit?.let { Span { Text(it) } }
                }
            }
        }
        Div({ classes("as-artwork-actions") }) {
            Input(InputType.File) {
                classes("d-none")
                attr("accept", "image/jpeg,image/png,image/webp")
                attr("aria-label", "Upload $name")
                ref {
                    input = it
                    onDispose { input = null }
                }
                onChange { event ->
                    event.target.files
                        ?.item(0)
                        ?.let { file -> section.onUpload(file.size.toLong()) { file.readBytes() } }
                    // The same file can be chosen again.
                    event.target.value = ""
                }
            }
            Button({
                classes("as-btn-secondary")
                attr("aria-label", "Upload an image as $name")
                onClick { input?.click() }
            }) { Text("Upload") }
            Button({
                classes("as-btn-secondary")
                attr("aria-label", "Choose $name automatically")
                // It keeps the focus after it was used.
                if (section.onReset == null) attr("aria-disabled", "true")
                onClick { section.onReset?.invoke() }
            }) { Text("Automatic") }
        }
    }
}

internal suspend fun Blob.readBytes(): ByteArray {
    val buffer = asDynamic().arrayBuffer().unsafeCast<Promise<ArrayBuffer>>().await()
    return Int8Array(buffer).unsafeCast<ByteArray>()
}
