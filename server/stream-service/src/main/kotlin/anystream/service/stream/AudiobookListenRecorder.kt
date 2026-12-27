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

import anystream.models.MetadataId
import anystream.models.PlaybackState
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

private val MIN_LISTENED = 60.seconds

/** Going on with the book after a shorter break is the same listen, also in its next file. */
private val MAX_BREAK = 30.minutes

/** What one player plays of an audiobook, also while it is too short to be stored. */
internal class AudiobookListening(
    val state: PlaybackState,
    var updatedAt: Instant,
) {
    var startedAt = updatedAt
        private set
    val bookId: MetadataId get() = state.metadataId
    var position: Duration = state.position
    var endedAt = updatedAt
    var listened = ZERO

    /** Null until it is stored. */
    var listenId: Int? = null

    /** The user removed it from the history. */
    var isDeleted = false

    /** What is played from here on is another listen, although the player was never closed. */
    fun restart(now: Instant) {
        startedAt = now
        endedAt = now
        listened = ZERO
        listenId = null
        isDeleted = false
    }
}

/** Writes what all users hear of audiobooks. Has to be guarded by the caller. */
internal class AudiobookListenRecorder(
    private val queries: StreamServiceQueries,
    private val clock: Clock = Clock.System,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Also those that ended a short time ago. */
    private val listenings = mutableListOf<AudiobookListening>()

    /** @param inUse of all other sessions. */
    suspend fun start(
        state: PlaybackState,
        replaced: AudiobookListening?,
        inUse: Collection<AudiobookListening>,
    ): AudiobookListening {
        val now = clock.now()
        listenings.removeAll { it !== replaced && it !in inUse && now - it.updatedAt > MAX_BREAK }
        val listening = replaced
            ?: listenings
                .filter { it !in inUse && !it.isDeleted && it.bookId == state.metadataId && it.state.userId == state.userId }
                .maxByOrNull { it.updatedAt }
                // What is played after clearing the history is a new listen.
                ?.takeIf { previous -> previous.listenId?.let { queries.hasAudiobookListen(it) } ?: true }
            ?: AudiobookListening(state, now).also(listenings::add)
        listening.position = state.position
        listening.updatedAt = now
        return listening
    }

    /** @param state with the current position of the player. */
    suspend fun update(
        listening: AudiobookListening,
        state: PlaybackState,
        device: String?,
        client: String?,
    ) {
        val now = clock.now()
        val elapsed = (now - listening.updatedAt).coerceIn(ZERO, MAX_UPDATE_INTERVAL)
        val listened = (state.position - listening.position).coerceIn(ZERO, elapsed)
        if (listened > ZERO && now - listening.endedAt > MAX_BREAK) listening.restart(now - listened)
        listening.listened += listened
        listening.position = state.position
        listening.updatedAt = now
        if (listened > ZERO) listening.endedAt = now
        if (listening.listened < MIN_LISTENED || listening.isDeleted) return
        try {
            // Without its id, the listen would be added again.
            withContext(NonCancellable) { store(listening, device, client) }
        } catch (e: DataAccessException) {
            // The next position tries it again.
            logger.error("Failed to store what was heard of '${listening.bookId}'", e)
        }
    }

    private suspend fun store(
        listening: AudiobookListening,
        device: String?,
        client: String?,
    ) {
        val id = listening.listenId
        if (id == null) {
            listening.listenId = queries.insertAudiobookListen(
                userId = listening.state.userId,
                bookId = listening.bookId,
                startedAt = listening.startedAt,
                endedAt = listening.endedAt,
                listened = listening.listened,
                device = device,
                client = client,
            )
        } else {
            listening.isDeleted = !queries.updateAudiobookListen(id, listening.endedAt, listening.listened)
        }
    }
}
