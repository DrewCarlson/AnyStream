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

/** The highest age that content is rated for. */
const val MAX_CONTENT_AGE = 21

/** Which titles and files a user can see and play. */
@Serializable
data class ContentAccess(
    /** Null for all libraries, also those that are added later. */
    val libraryIds: Set<LibraryId>? = null,
    /** Titles that are rated for older people are hidden, null for no limit. */
    val maxAge: Int? = null,
    /** Whether [maxAge] leaves titles visible whose rating is missing or unknown. */
    val allowsUnrated: Boolean = false,
) {
    val isLimited: Boolean get() = libraryIds != null || maxAge != null

    fun allowsLibrary(id: LibraryId): Boolean = libraryIds == null || id in libraryIds

    /** @param minAge the youngest age that a title is suitable for, null when nobody knows. */
    fun allowsAge(minAge: Int?): Boolean = maxAge == null || (if (minAge == null) allowsUnrated else minAge <= maxAge)

    companion object {
        /** For administrators, and for what the server does on its own. */
        val All = ContentAccess()
    }
}

/** What is allowed by all of them. */
fun Collection<ContentAccess>.intersection(): ContentAccess {
    val ageLimits = filter { it.maxAge != null }
    return ContentAccess(
        libraryIds = mapNotNull { it.libraryIds }.reduceOrNull(Set<LibraryId>::intersect),
        maxAge = ageLimits.mapNotNull { it.maxAge }.minOrNull(),
        allowsUnrated = ageLimits.isNotEmpty() && ageLimits.all { it.allowsUnrated },
    )
}

/** Each lets a user manage content or the server, where they reach every file. Limits don't apply to them. */
val PERMISSIONS_TO_SEE_EVERYTHING = setOf(Permission.Global, Permission.ManageCollection, Permission.ConfigureSystem)

val Set<Permission>.canSeeEverything: Boolean get() = any(PERMISSIONS_TO_SEE_EVERYTHING::contains)
