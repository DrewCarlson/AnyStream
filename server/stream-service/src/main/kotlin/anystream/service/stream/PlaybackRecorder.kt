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
package anystream.service.stream

import anystream.db.PlaybackDetails
import anystream.db.PlaybackHistoryDao
import anystream.di.ServerScope
import anystream.models.PlaybackMethod
import anystream.models.PlaybackState
import anystream.models.UserId
import anystream.models.api.PlaybackProgress
import anystream.models.isComplete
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

/** Less isn't worth remembering. */
private val MIN_WATCHED = 60.seconds

/** Players send their position every 5 seconds, but not while they are paused. */
internal val MAX_UPDATE_INTERVAL = 15.seconds

/** Playing the same file again after a shorter break continues its entry. */
private val MAX_BREAK = 30.minutes

/** One entry of the history, also while it isn't stored yet. */
internal class PlaybackRecording(
    var state: PlaybackState,
    var updatedAt: Instant,
    /** Whether it's watched on a channel. */
    val isLive: Boolean = false,
) {
    var startedAt = updatedAt
        private set
    var watched = ZERO

    /** When something was played last, without the pause after it. */
    var endedAt = updatedAt
    var details = PlaybackDetails()

    /** Stays when the user goes back afterwards. */
    var hasPlayedEnd = false

    /** Somebody who joined a channel for the end of a movie hasn't seen it. */
    val isComplete: Boolean get() = (hasPlayedEnd || state.isComplete) && (!isLive || watched >= state.runtime / 2)

    /** Null until it is stored. */
    var entryId: Int? = null

    /** The user removed it from the history, where it must not come back. */
    var isDeleted = false

    /** What is played from here on is another entry, although the player was never closed. */
    fun restart(now: Instant) {
        startedAt = now
        endedAt = now
        watched = ZERO
        details = PlaybackDetails()
        hasPlayedEnd = false
        entryId = null
        isDeleted = false
    }
}

/** Writes the history of all users. Has to be guarded by the caller. */
@SingleIn(ServerScope::class)
class PlaybackRecorder(
    private val historyDao: PlaybackHistoryDao,
    private val clock: Clock,
) {
    @Inject
    constructor(historyDao: PlaybackHistoryDao) : this(historyDao, Clock.System)

    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Also those that ended a short time ago. */
    private val recordings = mutableListOf<PlaybackRecording>()

    /**
     * @param state where the player starts.
     * @param replaced of the session that the new one replaces, which plays the same file for the same user.
     * @param inUse of all other sessions.
     * @param isLive whether a channel plays it, which never continues what was watched on demand or the other way around.
     */
    internal suspend fun start(
        state: PlaybackState,
        replaced: PlaybackRecording?,
        inUse: Collection<PlaybackRecording>,
        isLive: Boolean = false,
    ): PlaybackRecording {
        val now = clock.now()
        recordings.removeAll { it !== replaced && it !in inUse && now - it.updatedAt > MAX_BREAK }
        val recording = replaced
            // A channel can play the same file again right after it.
            ?.takeUnless { isLive && it.isComplete && !state.isComplete }
            ?: (recordings - inUse.toSet())
                .filter { it.isLive == isLive && it.canContinue(state) }
                .maxByOrNull { it.updatedAt }
                // What is played after clearing the history is a new entry.
                ?.takeIf { previous -> previous.entryId?.let { historyDao.exists(it) } ?: true }
            ?: PlaybackRecording(state, now, isLive).also(recordings::add)
        recording.state = state
        recording.updatedAt = now
        return recording
    }

    /** What was watched to the end is a new entry when it is played again. */
    private fun PlaybackRecording.canContinue(next: PlaybackState): Boolean =
        state.userId == next.userId && state.mediaLinkId == next.mediaLinkId && !isComplete

    /** What was the most demanding for the server counts for all of it, on the device where it was started. */
    private fun PlaybackDetails.with(other: PlaybackDetails): PlaybackDetails {
        val isMore = other.method != null && (method == null || other.method!! > method!!)
        return PlaybackDetails(
            device = device ?: other.device,
            client = client ?: other.client,
            isRemote = if (other.isRemote == true) true else isRemote ?: other.isRemote,
            method = if (isMore) other.method else method,
            reasons = if (isMore) other.reasons else reasons,
            height = if (isMore) other.height else height ?: other.height,
        )
    }

    /** @param state with the current position of the player. */
    internal suspend fun update(
        recording: PlaybackRecording,
        state: PlaybackState,
        details: PlaybackDetails = PlaybackDetails(),
    ) {
        val now = clock.now()
        // The position moves faster than the time after seeking or at a higher speed, and slower after a pause.
        val elapsed = (now - recording.updatedAt).coerceIn(ZERO, MAX_UPDATE_INTERVAL)
        val watched = (state.position - recording.state.position).coerceIn(ZERO, elapsed)
        // The credits after a pause still belong to what was finished before it.
        val isSameEnd = recording.isComplete && state.isComplete
        if (watched > ZERO && now - recording.endedAt > MAX_BREAK && !isSameEnd) recording.restart(now - watched)
        recording.watched += watched
        if (watched > ZERO) {
            recording.endedAt = now
            recording.details = recording.details.with(details)
        }
        // Only seeking to the end and back doesn't finish it.
        if (recording.state.isComplete && state.isComplete && watched > ZERO) recording.hasPlayedEnd = true
        recording.state = state
        recording.updatedAt = now
        if (recording.watched < MIN_WATCHED || recording.isDeleted) return
        try {
            // Without its id, the entry would be added again.
            withContext(NonCancellable) { store(recording) }
        } catch (e: DataAccessException) {
            // The next position tries it again.
            logger.error("Failed to store the history of file '${state.mediaLinkId}'", e)
        }
    }

    /** Whether the server already has all of what was played offline. */
    internal suspend fun isKnown(
        userId: UserId,
        progress: PlaybackProgress,
    ): Boolean {
        val updatedAt = historyDao.findOfflineUpdate(userId, progress.mediaLinkId, progress.startedAt)
        return updatedAt != null && updatedAt >= progress.updatedAt
    }

    /** @param state what [progress] is by the clock of the server, where it started at [PlaybackState.createdAt]. */
    internal suspend fun saveOffline(
        state: PlaybackState,
        progress: PlaybackProgress,
    ) {
        val watched = progress.watched.coerceIn(ZERO, state.updatedAt - state.createdAt)
        historyDao.saveOffline(
            state = state,
            startedAt = state.createdAt,
            watched = watched.takeIf { it >= MIN_WATCHED },
            sentStartedAt = progress.startedAt,
            sentUpdatedAt = progress.updatedAt,
            details = PlaybackDetails(method = PlaybackMethod.DIRECT),
        )
    }

    private suspend fun store(recording: PlaybackRecording) {
        val id = recording.entryId
        if (id == null) {
            recording.entryId = historyDao.insert(
                state = recording.state,
                startedAt = recording.startedAt,
                watched = recording.watched,
                isComplete = recording.isComplete,
                endedAt = recording.endedAt,
                details = recording.details,
                isLive = recording.isLive,
            )
        } else {
            recording.isDeleted = !historyDao.update(id, recording.watched, recording.isComplete, recording.endedAt, recording.details)
        }
    }
}
