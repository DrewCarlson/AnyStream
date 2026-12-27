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

import anystream.db.MusicListenDao
import anystream.di.ServerScope
import anystream.models.PlaybackState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import org.jooq.exception.DataAccessException
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Enough of a long track, for others it is their half. */
private val MAX_REQUIRED = 4.minutes

/** Going back from the last part of a track plays it again. */
private val END_LENGTH = 10.seconds

/** What one player plays of a track, also while it is too little for a listen. */
internal class MusicListening(
    var position: Duration,
    var updatedAt: Instant,
) {
    var startedAt = updatedAt
    var listened = ZERO

    /** Null until it is stored. */
    var listenId: Int? = null
}

/** Writes what all users listen to. Has to be guarded by the caller. */
@SingleIn(ServerScope::class)
class MusicListenRecorder(
    private val listenDao: MusicListenDao,
    private val clock: Clock,
) {
    @Inject
    constructor(listenDao: MusicListenDao) : this(listenDao, Clock.System)

    private val logger = LoggerFactory.getLogger(this::class.java)

    internal fun start(position: Duration) = MusicListening(position, clock.now())

    /** @param state with the current position of the player. */
    internal suspend fun update(
        listening: MusicListening,
        state: PlaybackState,
        device: String? = null,
        client: String? = null,
    ) {
        val now = clock.now()
        // A repeated track stays in its session.
        if (state.position < listening.position && listening.position >= state.runtime - END_LENGTH) {
            listening.startedAt = now
            listening.listened = ZERO
            listening.listenId = null
        }
        val elapsed = (now - listening.updatedAt).coerceIn(ZERO, MAX_UPDATE_INTERVAL)
        listening.listened += (state.position - listening.position).coerceIn(ZERO, elapsed)
        listening.position = state.position
        listening.updatedAt = now
        if (listening.listened < state.requiredTime) return
        try {
            // Without its id, the listen would be added again.
            withContext(NonCancellable) { store(listening, state, device, client) }
        } catch (e: DataAccessException) {
            // The next position tries it again.
            logger.error("Failed to store the listen of file '${state.mediaLinkId}'", e)
        }
    }

    private val PlaybackState.requiredTime: Duration
        get() = if (runtime > ZERO) minOf(runtime / 2, MAX_REQUIRED) else MAX_REQUIRED

    private suspend fun store(
        listening: MusicListening,
        state: PlaybackState,
        device: String?,
        client: String?,
    ) {
        val id = listening.listenId
        if (id == null) {
            listening.listenId = listenDao.insert(state.userId, state.mediaLinkId, listening.startedAt, listening.listened, device, client)
        } else {
            listenDao.update(id, listening.listened)
        }
    }
}
