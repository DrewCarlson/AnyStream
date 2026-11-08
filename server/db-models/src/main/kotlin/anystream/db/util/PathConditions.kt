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
package anystream.db.util

import org.jooq.Condition
import org.jooq.Field

/** Matches [basePath] and paths below it, comparing whole segments without wildcards. */
fun Field<String?>.isWithinPath(basePath: String): Condition {
    val separator = if ('\\' in basePath && '/' !in basePath) '\\' else '/'
    val base = basePath.trimEnd(separator)
    return eq(base).or(ge("$base$separator").and(lt("$base${separator + 1}")))
}

/** Matches like [isWithinPath], leaving out [excludedPaths] and everything below them. */
fun Field<String?>.isWithinPath(
    basePath: String,
    excludedPaths: List<String>,
): Condition = excludedPaths.fold(isWithinPath(basePath)) { condition, path -> condition.andNot(isWithinPath(path)) }
