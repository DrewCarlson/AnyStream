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
package anystream.models

import kotlinx.serialization.Serializable
import kotlin.math.roundToInt

/** What a user thinks of a movie, show or book, also the body to change it. */
@Serializable
data class PersonalRating(
    /** From 1 to [MAX], null for none. */
    val value: Int? = null,
) {
    companion object {
        /** Each star has two halves. */
        const val MAX = 10
        const val STARS = 5

        /** Like "4" or "3.5". */
        fun starsText(value: Int): String = if (value % 2 == 0) "${value / 2}" else "${value / 2}.5"

        /** Like "3.5 of 5 stars". */
        fun describe(value: Int): String = "${starsText(value)} of $STARS stars"
    }
}

/** What all users together think of a title. */
@Serializable
data class AverageRating(
    /** From 1 to [PersonalRating.MAX]. */
    val value: Double,
    /** How many users have rated it. */
    val count: Int,
) {
    /** In stars, always with one decimal like "4.2". */
    val starsText: String
        get() {
            val tenths = (value * PersonalRating.STARS * 10 / PersonalRating.MAX).roundToInt()
            return "${tenths / 10}.${tenths % 10}"
        }

    /** Like "3 ratings". */
    val countText: String get() = if (count == 1) "1 rating" else "$count ratings"

    /** For screen readers. */
    val description: String get() = "Average rating $starsText of ${PersonalRating.STARS} stars, $countText"
}
