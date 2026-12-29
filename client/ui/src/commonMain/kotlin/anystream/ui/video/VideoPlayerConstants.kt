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
package anystream.ui.video

import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

internal const val PLAYER_STATE_UPDATE_INTERVAL = 250L

/** For music and books while the app isn't visible. */
internal val HIDDEN_UPDATE_INTERVAL = 1.seconds
internal const val PLAYBACK_FAILED = "Couldn't play this video"

internal fun findFailureMessage(
    isMusic: Boolean,
    isBook: Boolean,
): String =
    when {
        isBook -> "Couldn't play this audiobook"
        isMusic -> "Couldn't play this track"
        else -> PLAYBACK_FAILED
    }

internal const val WAITING_FOR_CONNECTION = "No connection. Trying again…"

/** Infinite while nothing changes that anybody could see. */
internal fun findUpdateInterval(
    canAdvance: Boolean,
    isSeen: Boolean,
): Duration =
    when {
        // The buffer still fills while it is paused.
        isSeen -> if (canAdvance) PLAYER_STATE_UPDATE_INTERVAL.milliseconds else 1.seconds

        canAdvance -> HIDDEN_UPDATE_INTERVAL

        else -> Duration.INFINITE
    }
