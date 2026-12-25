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
package anystream.presentation.profile

import anystream.models.ContentAccess
import anystream.models.Library
import anystream.models.Permission
import anystream.models.canSeeEverything

private val AGES = listOf(0, 6, 10, 12, 13, 14, 15, 16, 17, 18)

/** What can be chosen as [ContentAccess.maxAge]. */
val ContentAccess.maxAgeOptions: List<Pair<Int?, String>>
    get() = listOf<Pair<Int?, String>>(null to "None") +
        (AGES + listOfNotNull(maxAge)).distinct().sorted().map { it to ageLabel(it) }

private fun ageLabel(age: Int): String = if (age == 0) "For all ages" else "Up to age $age"

/** Null without limits that apply. */
fun ContentAccess.label(
    permissions: Set<Permission>,
    libraries: List<Library>,
): String? {
    if (!isLimited || permissions.canSeeEverything) return null
    val visible = libraryIds?.let { ids -> libraries.filter { it.id in ids }.joinToString { it.name }.ifEmpty { "No libraries" } }
    return listOfNotNull(maxAge?.let(::ageLabel), visible).joinToString(" · ")
}
