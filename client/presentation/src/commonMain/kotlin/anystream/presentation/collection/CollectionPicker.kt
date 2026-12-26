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
package anystream.presentation.collection

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import anystream.client.AnyStreamClient
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.models.CollectionType
import anystream.models.MediaCollection
import anystream.models.MetadataId
import anystream.models.api.CollectionBody
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads the collections that people made, who then choose one for [mediaId].
 *
 * @param onDismiss once nothing is left to choose. The title is added in the background.
 * @param onAdd after it was added.
 */
@Composable
internal fun produceCollectionPicker(
    client: AnyStreamClient,
    mediaId: MetadataId,
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onFeedback: (CommandFeedback) -> Unit,
): CollectionPickerModel? {
    val scope = rememberCoroutineScope()
    if (!isOpen) return null

    fun addTo(
        name: String,
        findCollection: suspend () -> MediaCollection,
    ) {
        onDismiss()
        // Leaving the screen doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val feedback = try {
                    client.collections.add(findCollection().id, mediaId)
                    onAdd()
                    CommandFeedback("Added to $name", level = FeedbackLevel.Success)
                } catch (_: Throwable) {
                    CommandFeedback("Couldn't add to $name", "Check your connection and try again.", FeedbackLevel.Error)
                }
                onFeedback(feedback)
            }
        }
    }

    val request = client.collections.list(type = CollectionType.CUSTOM)
    val model by produceState(CollectionPickerModel(request.value)) {
        value = try {
            CollectionPickerModel(request.get())
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            if (value.collections != null) value else CollectionPickerModel(failure = "Couldn't load your collections.")
        }
    }
    return model.copy(
        onSelect = { addTo(it.name) { it } },
        onCreate = { name -> addTo(name) { client.collections.create(CollectionBody(name)) } },
        onDismiss = onDismiss,
    )
}
