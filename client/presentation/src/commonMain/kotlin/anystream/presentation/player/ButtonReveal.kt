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
package anystream.presentation.player

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.first
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

val REVEAL_TIME = 6.seconds

/** Longer pauses between two frames weren't seen, for example in the background. */
private val MAX_FRAME = 250.milliseconds

/** For how long a button on the picture shows itself. Before and after that it is only there with the controls. */
@Stable
class ButtonReveal(
    private val time: Duration = REVEAL_TIME,
) {
    private var left by mutableStateOf(ZERO)

    var isActive by mutableStateOf(false)
        private set

    /** What is left of the time, from 1 to 0. It changes with every frame. */
    val share: Float get() = (left / time).toFloat()

    fun start() {
        left = time
        isActive = true
    }

    fun end() {
        left = ZERO
        isActive = false
    }

    fun advance(by: Duration) {
        if (!isActive) return
        left = (left - by).coerceAtLeast(ZERO)
        if (left == ZERO) isActive = false
    }

    /**
     * Returns when the time is over.
     *
     * @param isHeld stops the time, for example while the user is about to press the button. Has to read snapshot state.
     */
    suspend fun countDown(isHeld: () -> Boolean) {
        while (isActive) {
            // Needs no frames meanwhile.
            snapshotFlow(isHeld).first { !it }
            var last = withFrameNanos { it }
            while (isActive && !isHeld()) {
                withFrameNanos { now ->
                    advance((now - last).nanoseconds.coerceAtMost(MAX_FRAME))
                    last = now
                }
            }
        }
    }
}
