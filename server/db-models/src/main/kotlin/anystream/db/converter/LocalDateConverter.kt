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

import kotlinx.datetime.LocalDate
import org.jooq.Converter

/** A day like 2026-03-12. */
@Suppress("UNUSED")
class LocalDateConverter : Converter<String, LocalDate> {
    override fun from(databaseObject: String?): LocalDate? = databaseObject?.let(LocalDate::parse)

    override fun to(userObject: LocalDate?): String? = userObject?.toString()

    override fun fromType(): Class<String> = String::class.java

    override fun toType(): Class<LocalDate> = LocalDate::class.java
}
