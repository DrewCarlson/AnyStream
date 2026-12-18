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
package anystream.ui.theme

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

/** The distances inside of and between elements. The margins of a screen depend on its size, see `screenMargin`. */
internal object Space {
    val xxs = 4.dp
    val xs = 8.dp
    val s = 12.dp
    val m = 16.dp
    val l = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
}

internal object Corners {
    /** Posters, pictures in lists and small controls. */
    val small = RoundedCornerShape(8.dp)

    /** Cards, groups of rows and menus. */
    val medium = RoundedCornerShape(12.dp)

    /** Sheets and dialogs. */
    val large = RoundedCornerShape(16.dp)

    /** Chips and buttons. */
    val full = CircleShape
}

/** Material takes the smallest shape for menus and the largest one for sheets and dialogs. */
internal val shapes = Shapes(
    extraSmall = Corners.medium,
    small = Corners.small,
    medium = Corners.medium,
    large = Corners.large,
    extraLarge = Corners.large,
)
