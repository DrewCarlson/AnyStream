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
import anystream.models.GrantedItemChange
import org.jooq.Converter

@Suppress("UNUSED")
class GrantedItemChangeListConverter : Converter<String, List<GrantedItemChange>> {
    override fun from(databaseObject: String?): List<GrantedItemChange>? = databaseObject?.let(json::decodeFromString)

    override fun to(userObject: List<GrantedItemChange>?): String? = userObject?.let(json::encodeToString)

    override fun fromType(): Class<String> = String::class.java

    @Suppress("UNCHECKED_CAST")
    override fun toType(): Class<List<GrantedItemChange>> = List::class.java as Class<List<GrantedItemChange>>
}
