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
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val POSITION_STEP = 15.seconds

/** Lets a player continue with its music after the app or tab was closed. */
class MusicQueueKeeper(
    private val store: MusicQueueStore,
) {
    private var keptQueue: MusicQueue? = null
    private var keptPosition = ZERO

    /** The queue and the position in its current track. */
    fun restore(): Pair<MusicQueue, Duration>? {
        val (stored, position) = store.read() ?: return null
        val queue = MusicQueue.of(stored) ?: return null
        keptQueue = queue
        keptPosition = position
        return queue to position
    }

    /**
     * Has to be called for every change.
     *
     * @param queue null without music, also while a book plays, as the server knows its position.
     * @param isPlaying then not every position is stored.
     */
    fun update(
        queue: MusicQueue?,
        position: Duration,
        isPlaying: Boolean = true,
    ) {
        when {
            queue == null -> if (keptQueue != null) store.clear()
            queue !== keptQueue -> store.write(queue.toStored(), position)
            position == keptPosition -> return
            isPlaying && (position - keptPosition).absoluteValue < POSITION_STEP -> return
            else -> store.writePosition(position)
        }
        keptQueue = queue
        keptPosition = position
    }
}
