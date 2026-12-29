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

import anystream.json
import org.jooq.Converter

/** A JSON list of numbers. */
@Suppress("UNUSED")
class IntListConverter : Converter<String, List<Int>> {
    override fun from(databaseObject: String?): List<Int>? = databaseObject?.let(json::decodeFromString)

    override fun to(userObject: List<Int>?): String? = userObject?.let(json::encodeToString)

    override fun fromType(): Class<String> = String::class.java

    @Suppress("UNCHECKED_CAST")
    override fun toType(): Class<List<Int>> = List::class.java as Class<List<Int>>
}
