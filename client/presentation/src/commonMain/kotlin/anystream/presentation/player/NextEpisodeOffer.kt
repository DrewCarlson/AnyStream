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
package anystream.presentation.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

const val NEXT_EPISODE_COUNTDOWN = 10

private val OFFER_TIME = 30.seconds

/** Of the runtime, for short episodes. */
private const val OFFER_SHARE = 0.03

/** Decides when to offer the next episode, create one for every episode that is played. */
@Stable
class NextEpisodeOffer {
    private var isNearEnd by mutableStateOf(false)
    var isDismissed by mutableStateOf(false)
        private set

    val isVisible: Boolean get() = isNearEnd && !isDismissed

    /** Until the next episode starts, null while nothing is counted down. */
    var secondsLeft: Int? by mutableStateOf(null)
        private set

    /**
     * Has to be called with every progress of the player.
     *
     * @param duration zero while it is unknown.
     * @param creditsStart see [findFinalCredits].
     */
    fun update(
        position: Duration,
        duration: Duration,
        hasEnded: Boolean,
        creditsStart: Duration? = null,
    ) {
        val isKnown = duration.isPositive()
        val offerTime = minOf(OFFER_TIME, duration * OFFER_SHARE)
        val isInCredits = creditsStart != null && position >= creditsStart
        isNearEnd = hasEnded || (isKnown && (isInCredits || duration - position <= offerTime))
        // The user went back to watch the end again.
        if (isKnown && !isNearEnd) isDismissed = false
    }

    fun dismiss() {
        isDismissed = true
    }

    /** Returns when the next episode has to start. */
    suspend fun countDown() {
        try {
            for (seconds in NEXT_EPISODE_COUNTDOWN downTo 1) {
                secondsLeft = seconds
                delay(1.seconds)
            }
        } finally {
            secondsLeft = null
        }
    }
}
