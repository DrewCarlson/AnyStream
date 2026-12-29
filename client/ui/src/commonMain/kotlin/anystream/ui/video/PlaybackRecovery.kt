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
package anystream.ui.video

import anystream.client.api.PlaybackFailure
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** A server that restarts is back soon, later there is no hurry. */
private val RECONNECT_DELAYS = listOf(2.seconds, 5.seconds, 10.seconds, 15.seconds)

private val MAX_RECONNECT_TIME = 10.minutes

private val RETRY_DELAY = 2.seconds

/** An error this close to the last one is the same one. */
private val RETRY_DISTANCE = 10.seconds

/** Decides when to try again, for sound that nobody watches. Create a new one for everything that is played. */
internal class PlaybackRecovery(
    private val clock: Clock = Clock.System,
) {
    @Volatile
    private var lostAt: Instant? = null
    private var reconnects = 0
    private var failedAt: Duration? = null

    /** Until the server is there again. */
    var isWaiting = false
        private set

    /** @return how long to wait before the next attempt, null to end with the error. */
    fun next(
        failure: PlaybackFailure,
        position: Duration,
    ): Duration? =
        when (failure) {
            PlaybackFailure.REFUSED -> null
            PlaybackFailure.CONNECTION -> nextReconnect()
            PlaybackFailure.MEDIA -> nextRetry(position)
        }

    private fun nextReconnect(): Duration? {
        val now = clock.now()
        val start = lostAt ?: now.also {
            lostAt = it
            reconnects = 0
        }
        if (now - start >= MAX_RECONNECT_TIME) return null
        isWaiting = true
        return RECONNECT_DELAYS[reconnects++.coerceAtMost(RECONNECT_DELAYS.lastIndex)]
    }

    private fun nextRetry(position: Duration): Duration? {
        val isSame = failedAt?.let { (position - it).absoluteValue < RETRY_DISTANCE } == true
        failedAt = position
        return RETRY_DELAY.takeUnless { isSame }
    }

    /** Has to be called when the server has answered. The stream can still fail. */
    fun onConnected() {
        isWaiting = false
    }

    /** Can be called from any thread. */
    fun onPlaying() {
        lostAt = null
    }
}
