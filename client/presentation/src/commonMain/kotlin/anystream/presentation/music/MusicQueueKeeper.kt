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
package anystream.presentation.music

import anystream.client.MusicQueueStore
import anystream.models.api.AudiobookResponse
import anystream.presentation.audiobook.toQueue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val POSITION_STEP = 15.seconds

/** Lets a player continue with its music after the app or tab was closed. */
class MusicQueueKeeper(
    private val store: MusicQueueStore,
) {
    private var keptQueue: MusicQueue? = null
    private var keptBook: AudiobookResponse? = null
    private var keptPosition = ZERO

    /** The queue and the position in its current track. */
    fun restore(): Pair<MusicQueue, Duration>? {
        val (stored, position) = store.read() ?: return null
        val queue = MusicQueue.of(stored) ?: return null
        keptQueue = queue
        keptPosition = position
        return queue to position
    }

    /** Also a book, or what the user has closed. With the position in the current track or the whole book. */
    fun findLast(): Pair<LastPlayed, Duration>? {
        val last = store.readLast() ?: return null
        val book = last.book
        val queue = if (book == null) {
            last.queue?.let(MusicQueue::of)
        } else {
            book.takeIf { it.parts.isNotEmpty() }?.run { toQueue(partAt(last.position)) }
        }
        return queue?.let { LastPlayed(it, book) to last.position }
    }

    /**
     * Has to be called for every change.
     *
     * @param queue null without music, also while a [book] plays.
     * @param isPlaying then not every position is stored.
     * @param book only when it should be found by [findLast].
     */
    fun update(
        queue: MusicQueue?,
        position: Duration,
        isPlaying: Boolean = true,
        book: AudiobookResponse? = null,
    ) {
        when {
            book != null && book !== keptBook -> store.writeBook(book.toStored(), position)
            book == null && queue == null -> if (keptQueue != null || keptBook != null) store.clear()
            book == null && queue !== keptQueue -> store.write(checkNotNull(queue).toStored(), position)
            position == keptPosition -> return
            isPlaying && (position - keptPosition).absoluteValue < POSITION_STEP -> return
            else -> store.writePosition(position)
        }
        keptQueue = queue
        keptBook = book
        keptPosition = position
    }

    /** The user is done with it, but can still continue without the app. */
    fun close() {
        store.close()
        keptQueue = null
        keptBook = null
    }

    fun clear() {
        store.clear()
        keptQueue = null
        keptBook = null
    }
}

/** @param book then [queue] has its files. */
data class LastPlayed(
    val queue: MusicQueue,
    val book: AudiobookResponse?,
)

/** Only what is needed to play it. */
private fun AudiobookResponse.toStored() =
    AudiobookResponse(book = book.copy(genres = emptyList()), parts = parts, chapters = chapters, speed = speed, libraryId = libraryId)
