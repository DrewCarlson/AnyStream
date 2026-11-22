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

/** Files of a library that are gone from the disk, those that disappeared last come first. */
@Serializable
data class MissingFilesResponse(
    /** Only the first ones of a large number. */
    val files: List<MissingFile>,
    val total: Int,
    /** After how many days the entries of these files are removed, 0 when they are kept. */
    val keptDays: Int,
)

@Serializable
data class MissingFile(
    val id: MediaLinkId,
    val path: String,
    /** In epoch milliseconds. */
    val missingSince: Long,
    /** The movie or show it belongs to. */
    val title: String? = null,
)

@Serializable
data class RemoveMissingFilesResponse(
    val removed: Int,
    /** Files that exist again, or whose disk seems to be disconnected. */
    val kept: Int,
)
