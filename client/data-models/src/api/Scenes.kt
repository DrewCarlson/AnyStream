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

import kotlinx.serialization.Serializable
import kotlin.time.Duration

/** A chapter of a video with a picture. */
@Serializable
data class Scene(
    val title: String,
    val start: Duration,
    /** On the server, without its address. */
    val pictureUrl: String,
)

/** What the chapter at [index] is called, many files have no [title] for them. */
fun chapterName(
    title: String?,
    index: Int,
): String = title?.ifBlank { null } ?: "Chapter ${index + 1}"
