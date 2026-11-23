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

/** What can be chosen, with the name for the user. All players can keep the pitch of the sound. */
val PLAYBACK_SPEEDS: List<Pair<Float, String>> = listOf(
    0.5f to "0.5×",
    0.75f to "0.75×",
    1f to "Normal",
    1.25f to "1.25×",
    1.5f to "1.5×",
    1.75f to "1.75×",
    2f to "2×",
)
