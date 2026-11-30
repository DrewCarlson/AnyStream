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
package anystream.ui.collection

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import anystream.models.CollectionId
import anystream.models.MediaCollection
import anystream.presentation.collection.CollectionPickerModel
import anystream.presentation.collection.CollectionsScreenModel
import anystream.presentation.collection.sizeLabel
import anystream.ui.components.MessageBar
import anystream.ui.components.ScreenHeader
import anystream.ui.components.StatusScreen
import anystream.ui.components.TextFieldKeys
import anystream.ui.components.navigationBarHeight
import anystream.ui.playlist.ListPicker
import anystream.ui.util.arrowKeys
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus
import anystream.ui.util.windowSize

@Composable
fun CollectionsScreen(
    model: CollectionsScreenModel,
    onCollectionClick: (CollectionId) -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var isCreating by rememberSaveable { mutableStateOf(false) }
    val loaded = model as? CollectionsScreenModel.Loaded
    val onCreate = loaded?.onCreate
    Box(modifier.fillMaxSize()) {
        Column {
            ScreenHeader("Collections", onBackClick) {
                if (onCreate != null) {
                    IconButton(onClick = { isCreating = true }, modifier = Modifier.keepsFocus(isFirst = loaded.collections.isEmpty())) {
                        Icon(Icons.Default.Add, contentDescription = "New collection")
                    }
                }
            }
            when (model) {
                CollectionsScreenModel.Loading -> StatusScreen()
                is CollectionsScreenModel.LoadingFailed -> StatusScreen(message = model.message, onRetry = model.onRetry)
                is CollectionsScreenModel.Loaded -> CollectionGrid(model.collections, onCollectionClick)
            }
        }
        MessageBar(
            message = loaded?.message,
            onDismiss = { loaded?.onMessageShown?.invoke() },
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = navigationBarHeight()),
        )
    }
    if (isCreating && onCreate != null) CollectionDialog("New collection", "Create", onCreate, onDismiss = { isCreating = false })
}

@Composable
private fun CollectionGrid(
    collections: List<MediaCollection>,
    onCollectionClick: (CollectionId) -> Unit,
) {
    if (collections.isEmpty()) {
        StatusScreen(message = "No collections yet. Movies that belong together show up here on their own.")
        return
    }
    val size = windowSize
    LazyVerticalGrid(
        columns = GridCells.Adaptive(size.posterWidth),
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(size.cardSpacing + 4.dp),
        horizontalArrangement = Arrangement.spacedBy(size.cardSpacing),
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 8.dp + navigationBarHeight()),
    ) {
        itemsIndexed(collections, key = { _, collection -> collection.id.value }) { index, collection ->
            CollectionCard(collection, { onCollectionClick(collection.id) }, Modifier.animateItem(), isFirst = index == 0)
        }
    }
}

@Composable
internal fun CollectionDialog(
    title: String,
    confirmLabel: String,
    onConfirm: (name: String, description: String) -> Unit,
    onDismiss: () -> Unit,
    name: String = "",
    description: String = "",
) {
    var newName by rememberSaveable { mutableStateOf(name) }
    var newDescription by rememberSaveable { mutableStateOf(description) }
    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.arrowKeys(),
        title = { Text(title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                TextFieldKeys { keys, isReadOnly ->
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it.take(MediaCollection.MAX_NAME_LENGTH) },
                        label = { Text("Name") },
                        readOnly = isReadOnly,
                        singleLine = true,
                        modifier = Modifier.takesFocus().then(keys),
                    )
                }
                TextFieldKeys { keys, isReadOnly ->
                    OutlinedTextField(
                        value = newDescription,
                        onValueChange = { newDescription = it.take(MediaCollection.MAX_DESCRIPTION_LENGTH) },
                        label = { Text("Description") },
                        readOnly = isReadOnly,
                        maxLines = 4,
                        modifier = keys,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onDismiss()
                    onConfirm(newName.trim(), newDescription.trim())
                },
                enabled = newName.isNotBlank(),
            ) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Lets the user choose a collection, or name a new one. */
@Composable
internal fun CollectionPicker(model: CollectionPickerModel) {
    ListPicker(
        title = "Add to collection",
        newLabel = "New collection",
        loadingLabel = "Loading collections",
        lists = model.collections,
        failure = model.failure,
        name = MediaCollection::name,
        detail = { it.sizeLabel },
        onSelect = model.onSelect,
        onCreate = model.onCreate,
        onDismiss = model.onDismiss,
    )
}
