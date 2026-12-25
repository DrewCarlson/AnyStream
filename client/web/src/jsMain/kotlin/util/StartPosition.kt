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

import org.w3c.dom.HTMLMediaElement
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS

/** `HTMLMediaElement.HAVE_NOTHING`. */
private const val HAVE_NOTHING: Short = 0

private val START_TOLERANCE = 500.milliseconds

/**
 * Lets the browser start at [position], otherwise the beginning of a stream is loaded first.
 * Does nothing once anything has loaded, see [moveTo].
 */
internal fun HTMLMediaElement.loadFrom(position: Duration) {
    if (readyState == HAVE_NOTHING && position > ZERO) currentTime = position.toDouble(SECONDS)
}

/** Does nothing when the browser is there already, as every seek can load the same part again. */
internal fun HTMLMediaElement.moveTo(position: Duration) {
    if ((currentTime.seconds - position).absoluteValue > START_TOLERANCE) currentTime = position.toDouble(SECONDS)
}
