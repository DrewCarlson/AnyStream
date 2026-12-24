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

import anystream.models.UserId
import kotlinx.serialization.Serializable

/** What somebody may do with the playlist of another user. */
@Serializable
enum class PlaylistRight {
    VIEW,

    /** Also to add, move and remove titles. */
    EDIT,
}

/** Who a playlist is or can be shared with, only for its owner. */
@Serializable
data class PlaylistPeople(
    /** The household of the owner, and everybody else who sees the playlist. */
    val people: List<PlaylistPerson>,
    /** Profiles without a login only share with their household. */
    val canInvite: Boolean,
)

@Serializable
data class PlaylistPerson(
    val id: UserId,
    val name: String,
    /** Null while the playlist isn't shared with them. */
    val right: PlaylistRight? = null,
)

@Serializable
data class PlaylistRightBody(
    val right: PlaylistRight,
)

/** For users outside of the household, as nobody can list all users of a server. */
@Serializable
data class PlaylistInviteBody(
    val username: String,
    val right: PlaylistRight = PlaylistRight.VIEW,
)
