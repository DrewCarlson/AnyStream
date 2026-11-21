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
package anystream.util

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds

private val SEEK_DELAY = 150.milliseconds

/** Adds up seeks that follow each other quickly, since each one can restart the encoder. */
@Stable
class PlayerSeeker(
    private val scope: CoroutineScope,
    private val position: () -> Duration,
    /** Zero while it is unknown, nothing can be sought then. */
    private val duration: () -> Duration,
    private val onSeek: (Duration) -> Unit,
) {
    /** Where playback will continue, null when nothing is pending. */
    var target: Duration? by mutableStateOf(null)
        private set

    /** Whether [target] follows the user until [commit] or [cancel], which can take any time. */
    var isMoving: Boolean by mutableStateOf(false)
        private set

    private var job: Job? = null

    fun seekBy(offset: Duration) = seekTo((target ?: position()) + offset)

    fun seekTo(position: Duration) {
        move(position)
        isMoving = false
        job = scope.launch {
            delay(SEEK_DELAY)
            commit()
        }
    }

    /** Only shows [position], until [commit] or [cancel]. */
    fun move(position: Duration) {
        job?.cancel()
        val duration = duration()
        target = position.takeIf { duration.isPositive() }?.coerceIn(ZERO, duration)
        isMoving = target != null
    }

    fun commit() {
        val position = target
        cancel()
        position?.let(onSeek)
    }

    fun cancel() {
        job?.cancel()
        target = null
        isMoving = false
    }
}

/** How far [x] is along a bar, from 0 to 1. */
fun shareOf(
    x: Double,
    left: Double,
    width: Double,
): Double = if (width > 0) ((x - left) / width).coerceIn(0.0, 1.0) else 0.0
