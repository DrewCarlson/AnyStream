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

import anystream.models.UserId
import anystream.models.UserStreamLimits
import anystream.models.bitrateLabel

/**
 * What a user may use for a stream. The messages have to fit into the reason of a closed socket, which has 123 bytes.
 *
 * @param accountId shares the limits with the profiles that it manages.
 * @param remoteBitrate for everyone outside the home, null at home and without a limit.
 */
class StreamLimits(
    val accountId: UserId,
    limits: UserStreamLimits,
    remoteBitrate: Int? = null,
    /** Why the user can't watch movies and episodes now, null when they can. */
    internal val viewingMessage: String? = null,
) {
    val maxStreams: Int? = limits.maxStreams
    val allowsEncoding: Boolean = limits.allowsEncoding

    /** For the whole stream, null for no limit. */
    val maxBitrate: Int? = listOfNotNull(limits.maxBitrate, remoteBitrate).minOrNull()

    /** Whether [maxBitrate] is the one for everyone outside the home. */
    val isBitrateRemote: Boolean = remoteBitrate != null && maxBitrate == remoteBitrate

    internal val streamsMessage: String
        get() = if (maxStreams == 1) {
            "Your account can only play one video at a time. Stop the other one first."
        } else {
            "Your account can only play $maxStreams videos at a time. Stop another one first."
        }

    /** Why nothing can be played when the video had to be converted. */
    internal fun encodingMessage(isOriginalTooLarge: Boolean): String =
        if (isOriginalTooLarge && maxBitrate != null) {
            val place = if (isBitrateRemote) "outside the home" else "for you"
            "The video needs more than the ${bitrateLabel(maxBitrate)} allowed $place, and your account can't convert it."
        } else {
            "This device can't play the original video, and your account can't convert it."
        }
}
