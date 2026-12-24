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
package anystream.models.api

import anystream.models.MediaLinkId
import kotlinx.serialization.Serializable

/** Whether something plays before the movies of a user, on all of their devices. */
@Serializable
data class CinemaMode(
    val isOn: Boolean = false,
)

/** A video before a movie. Playing one leaves no position and isn't part of the history. */
@Serializable
data class CinemaVideo(
    val mediaLinkId: MediaLinkId,
    /** What it is a trailer of, null for the video that administrators show before every movie. */
    val movieTitle: String? = null,
)

/** @property videos in the order they are played, empty when the movie starts at once. */
@Serializable
data class CinemaProgram(
    val videos: List<CinemaVideo> = emptyList(),
)
