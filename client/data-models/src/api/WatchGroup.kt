/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds

/** Several players that show the same moment of a title, as one of them sees it. */
@Serializable
data class WatchGroup(
    val id: WatchGroupId,
    val metadataId: MetadataId,
    /** The file for this user, others can have another one. */
    val mediaLinkId: MediaLinkId,
    val title: String,
    val subtitle: String? = null,
    /** Changes with the title and when somebody seeks, all players have to get ready again then. */
    val revision: Int,
    /** Of everybody at [time], which is the one of the server. */
    val position: Duration,
    val time: Long,
    /** What the group wants, it still waits for some members then. */
    val isPlaying: Boolean,
    /** Whether the position moves on now. */
    val isMoving: Boolean,
    val members: List<GroupMember>,
) {
    fun positionAt(serverTime: Long): Duration = if (isMoving) position + (serverTime - time).coerceAtLeast(0).milliseconds else position

    /** Empty while the group is paused. */
    val waitingFor: List<GroupMember> get() = if (isPlaying) members.filter(GroupMember::isWaitedFor) else emptyList()
}

@Serializable
data class GroupMember(
    val name: String,
    val device: String? = null,
    val isYou: Boolean = false,
    val isConnected: Boolean = true,
    /** Whether the player could play at once. */
    val isReady: Boolean = false,
    /** Nobody waits for players that have just joined or take too long. */
    val isWaitedFor: Boolean = false,
)
