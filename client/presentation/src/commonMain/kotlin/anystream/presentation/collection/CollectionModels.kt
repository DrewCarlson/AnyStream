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

import anystream.models.CollectionType
import anystream.models.MediaCollection
import anystream.presentation.core.ScreenModel
import anystream.presentation.home.HomePin
import anystream.presentation.library.Paging
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel

sealed interface CollectionsScreenModel : ScreenModel {
    data object Loading : CollectionsScreenModel

    data class Loaded(
        val collections: List<MediaCollection>,
        /** Null when the user can't. */
        val onCreate: ((name: String, description: String) -> Unit)? = null,
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : CollectionsScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
    ) : CollectionsScreenModel
}

sealed interface CollectionScreenModel : ScreenModel {
    data object Loading : CollectionScreenModel

    data class Loaded(
        val collection: MediaCollection,
        val cards: List<MediaCardModel>,
        /** Including those that aren't loaded yet. */
        val total: Int = cards.size,
        val paging: Paging = Paging.COMPLETE,
        val onLoadMore: () -> Unit = {},
        /** Plays all titles from the first one that wasn't watched. */
        val onPlay: () -> Unit = {},
        /** Until it is known what to play. */
        val isStartingPlayback: Boolean = false,
        /** Whether the user can change the name or delete it, only custom collections can be ordered. */
        val canEdit: Boolean = false,
        val onChange: (MediaCardAction.Change) -> Unit = {},
        val onEdit: (MediaCardAction.EditPlaylist) -> Unit = {},
        val onRename: (name: String, description: String) -> Unit = { _, _ -> },
        val onDelete: () -> Unit = {},
        /** To show it on the home screen, null when that isn't possible. */
        val homePin: HomePin? = null,
        val onRefresh: () -> Unit = {},
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : CollectionScreenModel

    data object NotFound : CollectionScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
    ) : CollectionScreenModel
}

/** To choose the collection that a title is added to. */
data class CollectionPickerModel(
    /** Null until they are loaded. */
    val collections: List<MediaCollection>? = null,
    /** Why they can't be shown. */
    val failure: String? = null,
    val onSelect: (MediaCollection) -> Unit = {},
    /** Adds the title to a new collection. */
    val onCreate: (name: String) -> Unit = {},
    val onDismiss: () -> Unit = {},
)

/** Like "12 titles", what a smart collection has is only known once it is open. */
val MediaCollection.sizeLabel: String
    get() = when {
        type == CollectionType.SMART -> "Smart collection"
        size == 1 -> "1 title"
        else -> "${size ?: 0} titles"
    }
