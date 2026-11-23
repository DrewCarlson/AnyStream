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
package anystream.util

import anystream.models.PlaybackSource
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

private val REQUIRED_TIME = 2.seconds

/** Progress is reported at least once per second, also at twice the speed. Larger steps are seeks. */
private val MAX_STEP = 2500.milliseconds

/** Browsers keep playing without a word when they can't decode one of the tracks, this finds out. */
internal class PlaybackCheck(
    private val source: PlaybackSource,
) {
    private var lastPosition: Duration? = null
    private var played = ZERO

    /** Browsers don't draw in the background, so a missing picture only counts after this time in view. */
    private var watched = ZERO

    /**
     * Has to be called with every progress of the player.
     *
     * @return whether the expected tracks play, null while that isn't known.
     */
    fun update(
        position: Duration,
        isVisible: Boolean,
        hasPicture: Boolean,
        hasSound: Boolean,
    ): Boolean? {
        val step = (position - (lastPosition ?: position)).takeIf { it in ZERO..MAX_STEP } ?: ZERO
        lastPosition = position
        played += step
        watched = if (isVisible) watched + step else ZERO
        val works = (hasPicture || !source.hasVideo) && (hasSound || !source.hasAudio)
        return when {
            works && played >= REQUIRED_TIME -> true
            !works && watched >= REQUIRED_TIME -> false
            else -> null
        }
    }
}
