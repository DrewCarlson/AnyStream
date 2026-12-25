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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.components.COLLECTION_ICON
import anystream.components.CollectionCard
import anystream.components.Dialog
import anystream.components.EmptyAction
import anystream.components.EmptyState
import anystream.components.PosterGridSkeleton
import anystream.models.MediaCollection
import anystream.presentation.collection.CollectionPickerModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.collection.sizeLabel
import org.jetbrains.compose.web.attributes.ButtonType
import org.jetbrains.compose.web.attributes.disabled
import org.jetbrains.compose.web.attributes.maxLength
import org.jetbrains.compose.web.attributes.type
import org.jetbrains.compose.web.dom.Button
import org.jetbrains.compose.web.dom.Div
import org.jetbrains.compose.web.dom.Form
import org.jetbrains.compose.web.dom.Label
import org.jetbrains.compose.web.dom.Text
import org.jetbrains.compose.web.dom.TextArea
import org.jetbrains.compose.web.dom.TextInput

private const val TITLE = "Collections"

@Composable
fun CollectionsScreen(model: CollectionsScreenModel) {
    when (model) {
        CollectionsScreenModel.Loading -> {
            ListPage(TITLE, hasBackButton = true) { Loading { PosterGridSkeleton(isSquare = true) } }
        }

        is CollectionsScreenModel.LoadingFailed -> {
            ListPageError(TITLE, model.message, hasBackButton = true, model.onRetry)
        }

        is CollectionsScreenModel.Loaded -> {
            CollectionsPage(model)
        }
    }
}

@Composable
private fun CollectionsPage(model: CollectionsScreenModel.Loaded) {
    var isCreating by remember { mutableStateOf(false) }
    val collections = model.collections
    val onCreate = model.onCreate
    PlaylistMessage(model.message, model.onMessageShown)
    ListPage(
        title = TITLE,
        count = collections.size.toString().takeIf { collections.isNotEmpty() },
        hasBackButton = true,
        actions = { if (onCreate != null && collections.isNotEmpty()) NewButton("New collection") { isCreating = true } },
    ) {
        if (collections.isEmpty()) {
            EmptyState(
                icon = COLLECTION_ICON,
                title = "No collections yet",
                body = "Movies from the same series are grouped here automatically.",
                action = EmptyAction("New collection", icon = "bi-plus-lg") { isCreating = true }.takeIf { onCreate != null },
            )
        } else {
            Div({ classes("as-poster-grid") }) {
                collections.forEach { key(it.id) { CollectionCard(it) } }
            }
        }
    }
    if (isCreating && onCreate != null) CollectionDialog("New collection", "Create", onCreate, onClose = { isCreating = false })
}

@Composable
internal fun CollectionDialog(
    title: String,
    confirmLabel: String,
    onConfirm: (name: String, description: String) -> Unit,
    onClose: () -> Unit,
    name: String = "",
    description: String = "",
) {
    var newName by remember { mutableStateOf(name) }
    var newDescription by remember { mutableStateOf(description) }
    Dialog(title, onClose) {
        Form(attrs = {
            addEventListener("submit") {
                it.preventDefault()
                if (newName.isNotBlank()) {
                    onClose()
                    onConfirm(newName.trim(), newDescription.trim())
                }
            }
        }) {
            Label(null, { classes("as-dialog-field") }) {
                Text("Name")
                TextInput(newName) {
                    classes("form-control")
                    maxLength(MediaCollection.MAX_NAME_LENGTH)
                    onInput { newName = it.value }
                }
            }
            Label(null, { classes("as-dialog-field") }) {
                Text("Description")
                TextArea(newDescription) {
                    classes("form-control")
                    maxLength(MediaCollection.MAX_DESCRIPTION_LENGTH)
                    onInput { newDescription = it.value }
                }
            }
            Div({ classes("as-dialog-actions") }) {
                CancelButton(onClose)
                Button({
                    classes("as-btn-primary")
                    type(ButtonType.Submit)
                    if (newName.isBlank()) disabled()
                }) { Text(confirmLabel) }
            }
        }
    }
}

/** Lets the user choose a collection, or name a new one. */
@Composable
internal fun CollectionPicker(model: CollectionPickerModel) {
    ListPicker(
        title = "Add to collection",
        newLabel = "New collection",
        lists = model.collections,
        failure = model.failure,
        onSelect = model.onSelect,
        onCreate = model.onCreate,
        onDismiss = model.onDismiss,
    ) { ListName(it.name, it.sizeLabel) }
}
