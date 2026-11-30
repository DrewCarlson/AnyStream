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
package anystream.service.stream.subtitle

import anystream.models.SubtitleCue
import anystream.models.SubtitleCues
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

/** As often as apps read them again while they don't have all, it makes the server read a part of the file. */
private val RELOAD_INTERVAL = 30.seconds

/** Players can load a bit ahead, but with more they have moved on from the first. */
private const val MAX_LOADS = 3

/**
 * What a player gets in segments, kept so that not every segment has to be read from the file.
 *
 * @param scope of the loads, which several requests can wait for. A failed one must not cancel it.
 */
internal class StreamedSubtitles(
    private val scope: CoroutineScope,
) {
    private class Load(
        val trackId: String,
        val position: Duration,
        val subtitles: Deferred<SubtitleCues>,
    ) {
        @OptIn(ExperimentalCoroutinesApi::class)
        fun includes(
            trackId: String,
            start: Duration,
        ): Boolean {
            val isDone = subtitles.isCompleted
            // Also true when it failed.
            if (trackId != this.trackId || subtitles.isCancelled) return false
            return start - position in ZERO..<RELOAD_INTERVAL || (isDone && subtitles.getCompleted().isComplete)
        }
    }

    /** The running ones and the newest, by when they were last needed. Guarded by itself. */
    private val loads = ArrayDeque<Load>()

    /**
     * What a track shows between [start] and [end], also when it is shown before or after that too.
     * Nothing when the player has moved on while it was loading.
     *
     * @param load all cues, or those around [start].
     */
    suspend fun getSegment(
        trackId: String,
        start: Duration,
        end: Duration,
        load: suspend () -> SubtitleCues,
    ): List<SubtitleCue> {
        val current = synchronized(loads) {
            val existing = loads.lastOrNull { it.includes(trackId, start) }?.also(loads::remove)
            val newest = existing ?: run {
                loads.removeAll { it.subtitles.isCompleted }
                if (loads.size == MAX_LOADS) loads.removeFirst().subtitles.cancel()
                Load(trackId, start, scope.async { load() })
            }
            newest.also(loads::add)
        }
        val subtitles = try {
            current.subtitles.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            return emptyList()
        }
        return subtitles.cues.filter { it.start < end && it.end > start }
    }
}
