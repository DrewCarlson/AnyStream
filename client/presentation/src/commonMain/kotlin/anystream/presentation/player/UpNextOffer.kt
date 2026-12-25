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
import anystream.models.COMPLETE_PERCENT
import anystream.models.findCreditsStart
import kotlinx.coroutines.delay
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

const val NEXT_EPISODE_COUNTDOWN = 10

/**
 * Decides when to show what is up next around the video, which gets small and goes on. Create one for everything
 * that is played. When the user dismisses it to watch the rest, nothing starts by itself either.
 */
@Stable
class UpNextOffer {
    private var isNearEnd by mutableStateOf(false)
    var isDismissed by mutableStateOf(false)
        private set

    /** Trailers and other extras play to their end, nothing follows them. */
    var isBonusFile by mutableStateOf(false)

    /** Whether the user has to confirm that something follows, nothing is counted down then. */
    var isAsking by mutableStateOf(false)
        private set

    val isVisible: Boolean get() = isNearEnd && !isDismissed && !isBonusFile

    /** The user watches the rest after all, only a button leads to what follows then. */
    val isWatchedToEnd: Boolean get() = isNearEnd && isDismissed && !isBonusFile

    /** Until the next episode starts, null while nothing is counted down. */
    var secondsLeft: Int? by mutableStateOf(null)
        private set

    /**
     * Has to be called with every progress of the player.
     *
     * @param duration zero while it is unknown.
     * @param creditsStart see [findCreditsStart].
     */
    fun update(
        position: Duration,
        duration: Duration,
        hasEnded: Boolean,
        creditsStart: Duration? = null,
    ) {
        val isKnown = duration.isPositive()
        isNearEnd = hasEnded || (isKnown && position >= (creditsStart ?: (duration * COMPLETE_PERCENT.toDouble())))
        // The user went back to watch the end again.
        if (isKnown && !isNearEnd) {
            isDismissed = false
            isAsking = false
        }
    }

    fun dismiss() {
        isDismissed = true
        isAsking = false
    }

    /** Whether the player has to close at the end, as nothing follows or the user didn't want it. */
    fun closesAtEnd(hasNext: Boolean): Boolean = !hasNext || isDismissed || isBonusFile

    /** Has to be called at the end when nobody seems to be watching, see [StillWatching]. */
    fun ask() {
        if (!isDismissed && !isBonusFile) isAsking = true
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
