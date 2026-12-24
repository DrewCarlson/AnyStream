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
package anystream.presentation.playlist

import anystream.models.UserListId
import anystream.models.api.Playlist
import anystream.presentation.core.ScreenModel
import anystream.presentation.home.HomePin
import anystream.presentation.media.MediaCardAction
import anystream.presentation.media.MediaCardModel
import anystream.presentation.media.PlayModel

sealed interface PlaylistsScreenModel : ScreenModel {
    data object Loading : PlaylistsScreenModel

    data class Loaded(
        val playlists: List<Playlist>,
        val onCreate: (name: String) -> Unit,
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : PlaylistsScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
    ) : PlaylistsScreenModel
}

sealed interface PlaylistScreenModel : ScreenModel {
    data object Loading : PlaylistScreenModel

    data class Loaded(
        val id: UserListId,
        val name: String,
        val cards: List<MediaCardModel>,
        /** Continues with the first title that wasn't watched. Null when nothing has a file. */
        val play: PlayModel?,
        val onChange: (MediaCardAction.Change) -> Unit = {},
        val onEdit: (MediaCardAction.EditPlaylist) -> Unit = {},
        val onRename: (name: String) -> Unit = {},
        val onDelete: () -> Unit = {},
        val sharing: PlaylistSharingModel = PlaylistSharingModel(),
        /** To show it on the home screen, null when that isn't possible. */
        val homePin: HomePin? = null,
        val onRefresh: () -> Unit = {},
        /** Something that failed. */
        val message: String? = null,
        val onMessageShown: () -> Unit = {},
    ) : PlaylistScreenModel

    data object NotFound : PlaylistScreenModel

    data class LoadingFailed(
        val message: String,
        val onRetry: () -> Unit,
    ) : PlaylistScreenModel
}

/** To choose the playlist that a title is added to. */
data class PlaylistPickerModel(
    /** Those that the user may change, null until they are loaded. */
    val playlists: List<Playlist>? = null,
    /** Why they can't be shown. */
    val failure: String? = null,
    val onSelect: (Playlist) -> Unit = {},
    /** Adds the title to a new playlist. */
    val onCreate: (name: String) -> Unit = {},
    val onDismiss: () -> Unit = {},
)
