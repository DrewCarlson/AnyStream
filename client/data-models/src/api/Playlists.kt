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
package anystream.models.api

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.UserListId
import anystream.models.UserMediaState
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable

@Poko
@Serializable
class Playlist(
    val id: UserListId,
    val name: String,
    /** The number of titles. */
    val size: Int,
    /** For the cover, a few titles or the shows of their episodes. Empty from older servers. */
    val posterIds: List<MetadataId> = emptyList(),
    /** Who shares it with the user, null for their own. */
    val ownerName: String? = null,
    /** Whether the user may change the titles. Only the owner renames, shares and deletes it. */
    val canEdit: Boolean = true,
    /** Whether others see this playlist of the user. */
    val isShared: Boolean = false,
)

@Poko
@Serializable
class PlaylistResponse(
    val playlist: Playlist,
    /** In the order they are played. */
    val items: List<PlaylistItem>,
    /** Of the user who asked, for every item. */
    val userStates: Map<MetadataId, UserMediaState> = emptyMap(),
)

/** A movie or episode. */
@Poko
@Serializable
class PlaylistItem(
    val metadataId: MetadataId,
    val title: String,
    /** Null for movies. */
    val episode: PlaylistEpisode? = null,
    val year: Int? = null,
    /** To play it, null while it has no file. */
    val mediaLinkId: MediaLinkId? = null,
)

/** Where an episode belongs. */
@Poko
@Serializable
class PlaylistEpisode(
    val showId: MetadataId,
    val show: String,
    val seasonNumber: Int,
    val number: Int,
)

/** To create a playlist or to rename it. */
@Serializable
data class PlaylistBody(
    val name: String,
) {
    companion object {
        const val MAX_NAME_LENGTH = 100
    }
}

@Serializable
data class MovePlaylistItemBody(
    /** The title that then follows, null to move it to the end. */
    val before: MetadataId? = null,
)

/** Titles that were in the playlist already are not [added] again. */
@Serializable
data class AddToPlaylistResponse(
    val added: Int,
)
