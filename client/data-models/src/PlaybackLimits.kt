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
package anystream.models

import kotlinx.serialization.Serializable

/** Anything lower would leave too little for the smallest picture. */
const val MIN_BANDWIDTH_LIMIT = 1_000_000

/** How much of the server a user can use at the same time, chosen by an administrator. */
@Serializable
data class UserStreamLimits(
    /** Null for no limit. */
    val maxStreams: Int? = null,
    /** The most bandwidth of each stream in bits per second, null for no limit. */
    val maxBitrate: Int? = null,
    /** Whether video may be converted. The sound always is when that is necessary. */
    val allowsEncoding: Boolean = true,
) {
    val isLimited: Boolean get() = this != UserStreamLimits()
}

/** Why the user can't choose everything in a player. */
@Serializable
data class PlaybackLimits(
    /** The most bandwidth that is allowed, when the original needs more. */
    val maxBitrate: Int? = null,
    /** Whether [maxBitrate] applies to everyone who isn't at home. */
    val isRemote: Boolean = false,
    /** Whether the video may be converted. */
    val allowsEncoding: Boolean = true,
) {
    /** What to tell next to the qualities. */
    val qualityNote: String
        get() = when {
            maxBitrate == null -> "Your account can only play original quality."
            isRemote -> "Your account is limited to ${bitrateLabel(maxBitrate)} away from home, so original quality isn't available."
            else -> "Your account is limited to ${bitrateLabel(maxBitrate)}, so original quality isn't available."
        }
}
