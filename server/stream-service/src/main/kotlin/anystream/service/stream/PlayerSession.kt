/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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

import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import java.security.SecureRandom

private const val STREAM_TOKEN_BYTES = 32

private val random = SecureRandom()

/** One connected player, it doesn't share anything with other players. */
class PlayerSession internal constructor(
    val id: PlaybackSessionId,
    initialState: PlaybackState,
    val method: PlaybackMethod,
    val reasons: Set<PlaybackReason>,
    val hasVideo: Boolean,
    val hasAudio: Boolean,
    val audioTrack: Int?,
) {
    /** Authorizes stream requests, where players cannot send a session header. */
    val token: String = ByteArray(STREAM_TOKEN_BYTES).also(random::nextBytes).toHexString()

    /** With the current position, also when it isn't stored. */
    @Volatile
    var state: PlaybackState = initialState
        internal set
}
