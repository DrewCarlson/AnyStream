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
package anystream.books

private val ISBN_DECORATION = Regex("urn:|isbn(?:-1[03])?|[\\s:-]", RegexOption.IGNORE_CASE)
private val ISBN_10 = Regex("\\d{9}[\\dX]")
private val ISBN_13 = Regex("97[89]\\d{10}")

/** Files write them like `urn:isbn:978-0-441-01359-3`. Null for other identifiers and wrong numbers. */
internal fun parseIsbn(text: String): String? {
    val isbn = text.replace(ISBN_DECORATION, "").uppercase()
    val digits = isbn.map { if (it == 'X') 10 else it.digitToIntOrNull() ?: return null }
    val isValid = when {
        ISBN_13.matches(isbn) -> digits.withIndex().sumOf { (index, digit) -> if (index % 2 == 0) digit else digit * 3 } % 10 == 0
        ISBN_10.matches(isbn) -> digits.withIndex().sumOf { (index, digit) -> (10 - index) * digit } % 11 == 0
        else -> false
    }
    return isbn.takeIf { isValid }
}
