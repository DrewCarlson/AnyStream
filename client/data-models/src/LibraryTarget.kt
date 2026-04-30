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

/**
 * Target of a library-level command. Variants are nested to avoid colliding
 * with the existing `Library`, `Directory`, and `MediaLink` entity types in
 * `anystream.models`.
 */
@Serializable
sealed interface LibraryTarget {
    @Serializable
    data class Library(
        val id: LibraryId,
        val path: String?,
    ) : LibraryTarget

    @Serializable
    data class Directory(
        val id: DirectoryId,
    ) : LibraryTarget

    @Serializable
    data class MediaLink(
        val id: MediaLinkId,
    ) : LibraryTarget
}
