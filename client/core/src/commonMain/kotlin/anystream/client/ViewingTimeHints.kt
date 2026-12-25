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
package anystream.client

import anystream.models.api.minutesLabel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

private const val FIRST_HINT_MINUTES = 5

/** Tells users with a limit that they have to stop soon, when 5 minutes are left and again for the last one. */
fun Flow<Int?>.viewingTimeHints(): Flow<String> =
    flow {
        var toldAt: Int? = null
        collect { minutesLeft ->
            val step = when {
                minutesLeft == null || minutesLeft > FIRST_HINT_MINUTES -> null
                minutesLeft > 1 -> FIRST_HINT_MINUTES
                else -> 1
            }
            if (step != null && minutesLeft != null && step != toldAt) {
                emit("${minutesLabel(minutesLeft)} of viewing time left today. Playback stops after that.")
            }
            toldAt = step
        }
    }
