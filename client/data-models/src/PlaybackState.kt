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
package anystream.models

val PlaybackState.completedPercent: Float
    get() = (position / runtime).coerceIn(0.0, 1.0).toFloat()

/** Next to the position in what players send about themselves. */
const val IS_PAUSED = "isPaused"

/** What a server sends during playback to players of users with a limit, the minutes they can go on watching or null. */
const val VIEWING_MINUTES_LEFT = "viewingMinutesLeft"

/** Before a server closes a player with a message to the user, as the reason of a closed socket can't have all of it. */
const val END_MESSAGE = "endMessage"

/** Of the runtime, when it isn't known where the credits start. */
const val COMPLETE_PERCENT = 0.9f

/** Only the credits are left, never true for an unknown runtime. */
val PlaybackState.isComplete: Boolean
    get() = runtime.isPositive() && completedPercent >= COMPLETE_PERCENT
