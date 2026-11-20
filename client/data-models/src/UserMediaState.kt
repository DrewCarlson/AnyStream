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
import kotlin.time.Instant

/** How far one user has watched a movie, episode, season or show. */
@Serializable
data class UserMediaState(
    /** When a movie or episode was last watched to the end. */
    val watchedAt: Instant? = null,
    /** Where it can be resumed, between 0 and 1. */
    val progress: Float? = null,
    /** Regular episodes that have a file and weren't watched, only for seasons and shows. */
    val unwatchedCount: Int? = null,
) {
    /** Also while it is watched again. */
    val isWatched: Boolean get() = watchedAt != null || unwatchedCount == 0
}
