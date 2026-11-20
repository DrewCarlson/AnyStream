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

/** Unknown names are read as [TITLE], so that older servers and apps keep working. */
enum class LibrarySort {
    TITLE,
    ADDED,
    RELEASED,
    RATING,

    /** Only for movies. */
    RUNTIME,
}

/** Which titles of a library to list and in which order, sent as query parameters with the same names. */
data class LibraryQuery(
    val sort: LibrarySort = LibrarySort.TITLE,
    /** Null for the usual direction: titles from A to Z, everything else from the highest. */
    val descending: Boolean? = null,
    val genre: TagId? = null,
    /** The first year of a decade. */
    val decade: Int? = null,
    val contentRating: String? = null,
    val watched: Boolean? = null,
)

/** The choices that lead to at least one title in a library. */
@Serializable
data class LibraryFilters(
    val genres: List<Genre> = emptyList(),
    val decades: List<Int> = emptyList(),
    val contentRatings: List<String> = emptyList(),
)
