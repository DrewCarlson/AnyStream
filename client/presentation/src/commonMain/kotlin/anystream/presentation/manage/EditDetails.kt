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
package anystream.presentation.manage

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.MediaType
import anystream.models.MetadataId
import anystream.models.api.EditedField
import anystream.models.api.MediaField
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The details of a title that a user can correct. */
data class EditDetailsModel(
    /** Null until they are loaded. */
    val fields: List<EditFieldModel>? = null,
    val isSaving: Boolean = false,
    /** False while something is empty that has to be there. */
    val canSave: Boolean = true,
    val error: String? = null,
    val onSave: () -> Unit = {},
    val onDismiss: () -> Unit = {},
)

data class EditFieldModel(
    val field: MediaField,
    val label: String,
    val text: String,
    val hint: String? = null,
    /** Whether a user has entered it, which updates leave alone. */
    val isLocked: Boolean = false,
    val onChange: (String) -> Unit = {},
    /** Goes back to what it was before somebody edited it. */
    val onUndo: () -> Unit = {},
)

/** @param onDismiss also after it was saved. */
@Composable
fun produceEditDetails(
    client: AnyStreamClient,
    id: MetadataId,
    onChange: () -> Unit,
    onDismiss: () -> Unit,
): EditDetailsModel {
    val scope = rememberCoroutineScope()
    val currentOnChange by rememberUpdatedState(onChange)
    val currentOnDismiss by rememberUpdatedState(onDismiss)
    var fields by remember(id) { mutableStateOf<Map<MediaField, EditedField>?>(null) }
    // Null gives a field back to the provider.
    val changes = remember(id) { mutableStateMapOf<MediaField, String?>() }
    var isSaving by remember(id) { mutableStateOf(false) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    LaunchedEffect(id) {
        try {
            fields = client.mediaEdit.find(id).fields
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            error = "Couldn't load the details. Check your connection and try again."
        }
    }

    fun dismiss() {
        // The server may have changed the title already.
        if (isSaving) currentOnChange()
        currentOnDismiss()
    }

    val canSave = changes.none { (field, text) -> field.isRequired && text != null && text.isBlank() }

    fun save() {
        if (isSaving || !canSave) return
        if (changes.isEmpty()) return currentOnDismiss()
        isSaving = true
        error = null
        scope.launch {
            try {
                client.mediaEdit.edit(id, changes.toMap())
                currentOnChange()
                currentOnDismiss()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                error = if (e.status == HttpStatusCode.UnprocessableEntity) {
                    "One of these values isn't valid. Check them and try again."
                } else {
                    "Couldn't save the changes. Check your connection and try again."
                }
            }
            isSaving = false
        }
    }

    val loaded = fields
    return EditDetailsModel(
        fields = loaded?.map { (field, stored) ->
            EditFieldModel(
                field = field,
                label = field.label(loaded.keys),
                text = (if (field in changes) changes[field] ?: stored.original else stored.value).orEmpty(),
                hint = field.hint,
                isLocked = if (field in changes) changes[field] != null else stored.isLocked,
                onChange = { if (it == stored.value.orEmpty()) changes -= field else changes[field] = it.take(field.maxLength) },
                onUndo = { if (stored.isLocked) changes[field] = null else changes -= field },
            )
        },
        isSaving = isSaving,
        canSave = canSave,
        error = error,
        onSave = ::save,
        onDismiss = ::dismiss,
    )
}

internal val Throwable.status: HttpStatusCode? get() = (this as? AnyStreamClientException)?.response?.status

/** @param others the fields of the same title, which tell what it is. */
private fun MediaField.label(others: Set<MediaField>): String {
    val isArtist = others == MediaField.of(MediaType.MUSIC_ARTIST).toSet()
    return when (this) {
        MediaField.TITLE -> if (isArtist) "Name" else "Title"
        MediaField.SORT_TITLE -> if (isArtist) "Sort name" else "Sort title"
        MediaField.ORIGINAL_TITLE -> "Original title"
        MediaField.TAGLINE -> "Tagline"
        MediaField.OVERVIEW if isArtist -> "Biography"
        MediaField.OVERVIEW -> if (MediaField.GENRES in others) "Description" else "Overview"
        MediaField.RELEASE_DATE -> "Release date"
        MediaField.CONTENT_RATING -> "Age rating"
        MediaField.AUTHORS -> "Authors"
        MediaField.NARRATORS -> "Narrators"
        MediaField.SERIES -> "Series"
        MediaField.SERIES_NUMBER -> "Number in the series"
        MediaField.YEAR -> "Year"
        MediaField.PUBLISHER -> "Publisher"
        MediaField.LANGUAGE -> "Language"
        MediaField.ISBN -> "ISBN"
        MediaField.GENRES -> "Genres"
        MediaField.ARTIST -> "Artist"
        MediaField.DISC_NUMBER -> "Disc number"
        MediaField.TRACK_NUMBER -> "Track number"
    }
}

/** What a title can't be without. */
val MediaField.isRequired: Boolean get() = this == MediaField.TITLE || this == MediaField.ARTIST

private val MediaField.hint: String?
    get() = when (this) {
        MediaField.AUTHORS, MediaField.NARRATORS, MediaField.GENRES -> "Separate several with commas"
        MediaField.RELEASE_DATE -> "Like 2004-10-08"
        else -> null
    }
