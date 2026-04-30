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

import org.jooq.Converter

/**
 * jOOQ's Kotlin code generator emits `AutoConverter<Long, Long>` for forced
 * `kotlin.Long` types using `Long::class.java`, which resolves to the **primitive**
 * `long.class`. `Convert.convert(null, long.class)` returns the primitive
 * default `0L` rather than null, silently corrupting nullable BIGINT columns.
 *
 * This converter forces the boxed `java.lang.Long` on both sides so null
 * round-trips cleanly through the binding layer.
 */
@Suppress("UNUSED")
class NullSafeLongConverter : Converter<Long, Long> {
    override fun fromType(): Class<Long> = java.lang.Long::class.java as Class<Long>

    override fun toType(): Class<Long> = java.lang.Long::class.java as Class<Long>

    override fun from(databaseObject: Long?): Long? = databaseObject

    override fun to(userObject: Long?): Long? = userObject
}
