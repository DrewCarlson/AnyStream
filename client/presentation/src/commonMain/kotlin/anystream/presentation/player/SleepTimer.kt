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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.minutes

/** @property minutes null for the end of what is playing then. */
enum class SleepTime(
    val minutes: Int?,
    val label: String,
) {
    MINUTES_15(15, "15 minutes"),
    MINUTES_30(30, "30 minutes"),
    MINUTES_45(45, "45 minutes"),
    MINUTES_60(60, "60 minutes"),
    END(null, "At the end of the video"),
}

/** Pauses playback for users who fall asleep. It is kept while one episode follows the other. */
class SleepTimer(
    private val scope: CoroutineScope,
    private val onSleep: () -> Unit,
) {
    data class State(
        val time: SleepTime,
        /** Rounded up, null for [SleepTime.END]. */
        val minutesLeft: Int?,
    )

    private val _state = MutableStateFlow<State?>(null)

    /** Null while it is off. */
    val state: StateFlow<State?> = _state.asStateFlow()

    private var job: Job? = null

    /** Starts again when [time] was chosen before, null turns it off. */
    fun choose(time: SleepTime?) {
        job?.cancel()
        _state.value = time?.let { State(it, it.minutes) }
        val minutes = time?.minutes ?: return
        job = scope.launch {
            for (left in minutes downTo 1) {
                _state.value = State(time, left)
                delay(1.minutes)
            }
            sleep()
        }
    }

    /** Has to be called whenever the player is at the end, also when the timer is set there. */
    fun onEnded() {
        if (_state.value?.time == SleepTime.END) sleep()
    }

    private fun sleep() {
        // First, or the next episode could start in between.
        onSleep()
        _state.value = null
    }
}

val SleepTimer.State.detail: String? get() = minutesLeft?.let { "Pauses in $it min" }
