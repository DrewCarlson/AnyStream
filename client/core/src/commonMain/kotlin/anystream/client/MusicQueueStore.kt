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
package anystream.client

import anystream.models.UserId
import anystream.models.api.MusicTrack
import kotlinx.serialization.Serializable
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

private const val QUEUE_KEY = "MUSIC_QUEUE"

/** On its own, because it changes all the time and the queue can be long. */
private const val POSITION_KEY = "MUSIC_POSITION"

@Serializable
data class StoredMusicQueue(
    val tracks: List<MusicTrack>,
    /** Indexes of [tracks] in the order they are played in. */
    val order: List<Int>,
    /** The index of the current track in [order]. */
    val position: Int,
    val isShuffled: Boolean = false,
    val repeat: String? = null,
)

/** Keeps the music on this device for the next start, only for the user who listened to it. */
class MusicQueueStore(
    private val dataStore: SessionDataStore,
    private val sessionManager: SessionManager,
) {
    @Serializable
    private data class Content(
        val userId: UserId,
        val queue: StoredMusicQueue,
    )

    /** With the position in the current track. */
    fun read(): Pair<StoredMusicQueue, Duration>? {
        val content = dataStore.readJson<Content>(QUEUE_KEY)?.takeIf { it.userId == sessionManager.fetchUser()?.id }
        if (content == null) {
            clear()
            return null
        }
        return content.queue to (dataStore.read(POSITION_KEY)?.toLongOrNull()?.milliseconds ?: ZERO)
    }

    fun write(
        queue: StoredMusicQueue,
        position: Duration,
    ) {
        val userId = sessionManager.fetchUser()?.id ?: return
        writePosition(position)
        store(QUEUE_KEY, json.encodeToString(Content(userId, queue)))
    }

    fun writePosition(position: Duration) = store(POSITION_KEY, position.inWholeMilliseconds.toString())

    fun clear() {
        dataStore.remove(QUEUE_KEY)
        dataStore.remove(POSITION_KEY)
    }

    private fun store(
        key: String,
        value: String,
    ) {
        try {
            dataStore.write(key, value)
        } catch (e: Throwable) {
            // Browsers limit the space, and the music goes on without it.
            println("[music] the queue can't be stored: $e")
        }
    }
}
