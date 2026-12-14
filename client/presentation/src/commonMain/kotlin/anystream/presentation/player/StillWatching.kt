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
package anystream.presentation.player

import kotlin.time.Duration.Companion.hours
import kotlin.time.TimeSource

const val STILL_WATCHING = "Are you still watching?"

private const val MAX_AUTOMATIC_STARTS = 3
private val MAX_TIME_WITHOUT_INPUT = 2.hours

/** Notices when one episode follows the other although nobody seems to be there. */
class StillWatching(
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val isOn: () -> Boolean = { true },
) {
    private var automaticStarts = 0
    private var lastInput = timeSource.markNow()

    /** Whether to ask before another episode starts by itself. */
    val isUnsure: Boolean
        get() = automaticStarts >= MAX_AUTOMATIC_STARTS && lastInput.elapsedNow() >= MAX_TIME_WITHOUT_INPUT && isOn()

    /** Has to be called for everything a person does, also with media keys and other devices. */
    fun onInput() {
        automaticStarts = 0
        lastInput = timeSource.markNow()
    }

    fun onAutomaticStart() {
        automaticStarts++
    }
}
