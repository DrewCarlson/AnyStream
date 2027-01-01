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
import anystream.models.api.AudiobookResponse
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

/** What was heard last, with a [queue] or a [book]. */
data class LastAudio(
    val queue: StoredMusicQueue?,
    val book: AudiobookResponse?,
    /** In the current track or the whole book. */
    val position: Duration,
)

/** Keeps the music on this device for the next start, only for the user who listened to it. Also the last book. */
class MusicQueueStore(
    private val dataStore: SessionDataStore,
    private val sessionManager: SessionManager,
) {
    @Serializable
    private data class Content(
        val userId: UserId,
        val queue: StoredMusicQueue? = null,
        val book: AudiobookResponse? = null,
        val isClosed: Boolean = false,
    )

    private fun readContent(): Content? {
        val content = dataStore
            .readJson<Content>(QUEUE_KEY)
            ?.takeIf { it.userId == sessionManager.fetchUser()?.id && (it.queue != null || it.book != null) }
        if (content == null) clear()
        return content
    }

    private fun readPosition(): Duration = dataStore.read(POSITION_KEY)?.toLongOrNull()?.milliseconds ?: ZERO

    /** The music with the position in the current track, null when the user closed it or a book was heard since. */
    fun read(): Pair<StoredMusicQueue, Duration>? = readContent()?.takeUnless { it.isClosed }?.queue?.let { it to readPosition() }

    /** Also what isn't there any more when the app starts. */
    fun readLast(): LastAudio? = readContent()?.let { LastAudio(it.queue, it.book, readPosition()) }

    fun write(
        queue: StoredMusicQueue,
        position: Duration,
    ) = write(position) { Content(it, queue = queue) }

    /** Replaces the music. */
    fun writeBook(
        book: AudiobookResponse,
        position: Duration,
    ) = write(position) { Content(it, book = book) }

    private fun write(
        position: Duration,
        createContent: (UserId) -> Content,
    ) {
        val userId = sessionManager.fetchUser()?.id ?: return
        // It belongs to what was heard before.
        dataStore.remove(POSITION_KEY)
        if (store(QUEUE_KEY, json.encodeToString(createContent(userId)))) writePosition(position) else clear()
    }

    fun writePosition(position: Duration) {
        store(POSITION_KEY, position.inWholeMilliseconds.toString())
    }

    /** Only [readLast] knows it from now on. */
    fun close() {
        readContent()?.let { store(QUEUE_KEY, json.encodeToString(it.copy(isClosed = true))) }
    }

    fun clear() {
        dataStore.remove(QUEUE_KEY)
        dataStore.remove(POSITION_KEY)
    }

    /** @return false when nothing was stored. */
    private fun store(
        key: String,
        value: String,
    ): Boolean =
        try {
            dataStore.write(key, value)
            true
        } catch (e: Throwable) {
            // Browsers limit the space, and the music goes on without it.
            println("[music] the queue can't be stored: $e")
            false
        }
}
