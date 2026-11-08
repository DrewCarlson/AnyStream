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
package anystream.service.stream

import anystream.models.MediaLinkId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

private const val STREAM_TOKEN_BYTES = 32

data class StreamGrant(
    val playbackStateId: PlaybackStateId,
    val mediaLinkId: MediaLinkId,
    val userId: UserId,
)

/** Tokens that authorize HLS requests, where players cannot send a session header. */
internal class StreamTokens {
    private val random = SecureRandom()
    private val grants = ConcurrentHashMap<String, StreamGrant>()

    fun issue(state: PlaybackState): String {
        val token = ByteArray(STREAM_TOKEN_BYTES).also(random::nextBytes).toHexString()
        grants[token] = StreamGrant(state.id, state.mediaLinkId, state.userId)
        return token
    }

    fun find(
        token: String,
        mediaLinkId: MediaLinkId,
    ): StreamGrant? = grants[token]?.takeIf { it.mediaLinkId == mediaLinkId }

    fun find(token: String): StreamGrant? = grants[token]

    fun revoke(token: String): StreamGrant? = grants.remove(token)

    fun isInUse(playbackStateId: PlaybackStateId): Boolean = grants.values.any { it.playbackStateId == playbackStateId }

    fun revokeAll(playbackStateId: PlaybackStateId) {
        grants.values.removeIf { it.playbackStateId == playbackStateId }
    }
}
