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

import kotlin.time.Duration

/** Next to the audio tracks and subtitles of a player, the server keeps what was chosen. */
const val REMEMBERED_TRACKS_NOTE = "Your choice is remembered for this movie or show."

/** How long it takes to play the rest, null when that isn't known or nothing is left. */
fun playingTimeLeft(
    position: Duration,
    duration: Duration,
    speed: Double = 1.0,
): Duration? =
    if (duration.isPositive() && duration.isFinite() && speed > 0) ((duration - position) / speed).takeIf(Duration::isPositive) else null
