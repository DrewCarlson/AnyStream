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
package anystream.db.converter

import anystream.models.MediaLinkId
import kotlinx.serialization.json.Json
import org.jooq.Converter

/** A JSON list of plain ids. */
@Suppress("UNUSED")
class MediaLinkIdListConverter : Converter<String, List<MediaLinkId>> {
    override fun from(databaseObject: String?): List<MediaLinkId>? =
        databaseObject?.let { Json.decodeFromString<List<String>>(it).map(::MediaLinkId) }

    override fun to(userObject: List<MediaLinkId>?): String? = userObject?.let { ids -> Json.encodeToString(ids.map { it.value }) }

    override fun fromType(): Class<String> = String::class.java

    @Suppress("UNCHECKED_CAST")
    override fun toType(): Class<List<MediaLinkId>> = List::class.java as Class<List<MediaLinkId>>
}
