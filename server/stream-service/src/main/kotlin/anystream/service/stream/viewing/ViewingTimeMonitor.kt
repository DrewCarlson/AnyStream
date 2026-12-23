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
package anystream.service.stream.viewing

import anystream.di.ServerScope
import anystream.models.UserId
import anystream.service.stream.MAX_UPDATE_INTERVAL
import anystream.service.stream.PlayerSession
import anystream.service.stream.StreamService
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.delay
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

private val INTERVAL = 5.seconds

/**
 * Counts how long managed profiles watch, tells their players how much time is left and ends them after it. A profile that
 * watches with several players at the same time uses its time once.
 */
@SingleIn(ServerScope::class)
@Inject
class ViewingTimeMonitor(
    private val streamService: StreamService,
    private val viewingTimes: ViewingTimes,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    suspend fun run() {
        var updatedAt = TimeSource.Monotonic.markNow()
        while (true) {
            delay(INTERVAL)
            // Nobody watches while the computer sleeps.
            val elapsed = updatedAt.elapsedNow().coerceAtMost(MAX_UPDATE_INTERVAL)
            updatedAt = TimeSource.Monotonic.markNow()
            update(elapsed, Clock.System.now())
        }
    }

    /** @param elapsed since the last call. */
    internal suspend fun update(
        elapsed: Duration,
        now: Instant,
    ) {
        streamService.findVideoSessions().groupBy { it.state.userId }.forEach { (userId, sessions) ->
            try {
                update(userId, sessions, elapsed, now)
            } catch (e: DataAccessException) {
                logger.error("Failed to update the viewing time of user '$userId'", e)
            }
        }
    }

    private suspend fun update(
        userId: UserId,
        sessions: List<PlayerSession>,
        elapsed: Duration,
        now: Instant,
    ) {
        val isWatching = sessions.any { it.isPlaying(now) }
        val state = if (isWatching) viewingTimes.addWatched(userId, elapsed) else viewingTimes.find(userId)
        val message = state?.message
        sessions.forEach { session ->
            session.viewingMinutesLeft = state?.minutesLeft
            if (message != null) streamService.closeSession(session, message)
        }
    }
}
