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

import kotlin.math.absoluteValue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** Told where the delay and the look would be changed otherwise. */
const val BURNED_SUBTITLES = "These subtitles are part of the picture, so their look and timing can't be changed."

val DELAY_STEP = 100.milliseconds

/** What can be added to a delay at once. */
val DELAY_STEPS = listOf((-1).seconds, -DELAY_STEP, DELAY_STEP, 1.seconds)

/** Like "+0.1 s". */
val Duration.delayStepLabel: String get() = (if (isNegative()) "−" else "+") + secondsLabel

/** Like "0.3 s later". */
val Duration.delayLabel: String
    get() = when {
        this == ZERO -> "As in the file"
        isNegative() -> "$secondsLabel earlier"
        else -> "$secondsLabel later"
    }

private val Duration.secondsLabel: String
    get() {
        val tenths = (inWholeMilliseconds / 100).absoluteValue
        return if (tenths % 10 == 0L) "${tenths / 10} s" else "${tenths / 10}.${tenths % 10} s"
    }
