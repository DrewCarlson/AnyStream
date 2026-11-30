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

@Serializable
enum class CollectionType {
    /** Movies that belong together, known by the metadata provider. */
    AUTOMATIC,

    /** Chosen by people. */
    CUSTOM,

    /** Whatever a filter finds in a library. */
    SMART,
}

/** Movies and shows for everybody who can see them. */
@Serializable
data class MediaCollection(
    val id: CollectionId,
    val name: String,
    val type: CollectionType,
    val description: String? = null,
    /** How many titles the user can see, null when only opening it tells. */
    val size: Int? = null,
    /** The first titles, whose posters stand for the collection. */
    val posterIds: List<MetadataId> = emptyList(),
) {
    companion object {
        const val MAX_NAME_LENGTH = 100
        const val MAX_DESCRIPTION_LENGTH = 2000
    }
}
