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
package anystream.service.subsonic

import anystream.models.ContentAccess
import anystream.models.MetadataId
import anystream.models.Permission
import anystream.models.UserId
import io.ktor.http.Parameters

/** What an app wants to know or do for a user. */
internal class SubsonicRequest(
    private val parameters: Parameters,
    val userId: UserId,
    val username: String,
    val permissions: Set<Permission>,
    val access: ContentAccess,
) {
    fun text(name: String): String? = parameters[name]?.trim()?.ifEmpty { null }

    fun texts(name: String): List<String> = parameters.getAll(name).orEmpty()

    fun requireText(name: String): String =
        text(name) ?: throw SubsonicException(SubsonicError.MISSING_PARAMETER, "The parameter '$name' is missing")

    fun requireId(name: String = "id"): MetadataId = MetadataId(requireText(name))

    fun ids(name: String): List<MetadataId> = texts(name).map(::MetadataId)

    fun number(name: String): Int? = text(name)?.toIntOrNull()?.coerceAtLeast(0)

    /** How many are wanted, apps ask for the next ones with an offset. */
    fun count(
        name: String,
        default: Int,
    ): Int = (number(name) ?: default).coerceAtMost(MAX_COUNT)

    companion object {
        private const val MAX_COUNT = 500
    }
}
