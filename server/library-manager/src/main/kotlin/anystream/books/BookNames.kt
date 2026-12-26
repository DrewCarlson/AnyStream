/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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

import java.text.Normalizer

private const val SEPARATOR = " - "
private val BRACKETS = Regex("\\s*(?:\\([^)]*\\)|\\[[^]]*]|\\{[^}]*})\\s*")
private val YEAR = Regex("[(\\[](\\d{4})(?:[-/][^)\\]]*)?[)\\]]")
private val NUMBER_AT_START = Regex("(\\d{1,3}(?:\\.\\d{1,2})?)(?:\\s*-\\s+|\\.\\s+)(.*\\D.*)")

/** Like `Title 012`, `Title #12`, `Title v02`, `Title - Vol. 2` and `Title c001 (of 4)`. */
private val NUMBER_AT_END = Regex(
    "(?:(.*?)[\\s,-]*\\s)?(?:#|no\\.?\\s*|v(?:ol(?:ume)?)?\\.?\\s*|c(?:h(?:apter)?)?\\.?\\s*|issue\\s*)?" +
        "(\\d{1,4}(?:\\.\\d{1,2})?)(?:\\s+of\\s+\\d+)?",
    RegexOption.IGNORE_CASE,
)

private val NUMBER_IN_MIDDLE = Regex("(.*\\D)\\s+(?:#|v(?:ol)?\\.?\\s*)?(\\d{1,3}(?:\\.\\d{1,2})?)\\s+-\\s+(.+)", RegexOption.IGNORE_CASE)

/** What the metadata of a file or its name says, all of it can be missing. */
internal data class BookTags(
    val title: String? = null,
    val author: String? = null,
    val series: String? = null,
    val number: String? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    val description: String? = null,
    val isRightToLeft: Boolean = false,
    val isbn: String? = null,
    val publisher: String? = null,
    val language: String? = null,
)

/** Names are written differently, even those of one book in two formats. */
internal fun normalizeName(name: String): String =
    Normalizer
        .normalize(name, Normalizer.Form.NFKC)
        .trim()
        .lowercase()
        .replace('\u2019', '\'')
        .replace(WHITESPACE, " ")

/** `003` and `3` are the same, everything that isn't a number stays out of the order of a series. */
internal fun normalizeNumber(number: String): String? =
    number
        .trim()
        .toBigDecimalOrNull()
        ?.takeIf { it.signum() >= 0 && it.scale() in -6..3 && it.precision() - it.scale() <= 6 }
        ?.stripTrailingZeros()
        ?.toPlainString()

/** Like `Author/Series/01 - Title` or `Author - Title (1999)`, from [folders] below the root of the library. */
internal fun parseBookNames(
    folders: List<String>,
    fileName: String,
): BookTags {
    val (name, year) = clean(fileName)
    val folder = folders.firstOrNull()?.let { clean(it).first }
    NUMBER_AT_START.matchEntire(name)?.let { match ->
        val (number, title) = match.destructured
        val series = folders.drop(1).lastOrNull()?.let { clean(it).first }
        return BookTags(title.trim(), folder, series, normalizeNumber(number).takeIf { series != null }, year)
    }
    val left = name.substringBefore(SEPARATOR).trim()
    val right = name.substringAfter(SEPARATOR).trim()
    return when {
        SEPARATOR !in name || left.none(Char::isLetter) -> {
            BookTags(name, folder.takeIf { it?.let(::normalizeName) != normalizeName(name) }, year = year)
        }

        // Calibre calls them `Title - Author`, in the folder of the author.
        folder != null && normalizeName(folder) == normalizeName(right) -> {
            BookTags(left, right, year = year)
        }

        else -> {
            BookTags(right, left, year = year)
        }
    }
}

/** Like `Series/Series 003 (2012)`, `Series 03 - Title`, or `Series (2012)/003` with only a number. */
internal fun parseComicNames(
    folders: List<String>,
    fileName: String,
): BookTags {
    val (name, ownYear) = clean(fileName)
    val (folder, folderYear) = folders.lastOrNull()?.let(::clean) ?: (null to null)
    val year = ownYear ?: folderYear
    NUMBER_IN_MIDDLE.matchEntire(name)?.let { match ->
        val (series, number, title) = match.destructured
        return BookTags(title.trim(), series = series.trim(), number = normalizeNumber(number), year = year)
    }
    NUMBER_AT_START.matchEntire(name)?.takeIf { folder != null }?.let { match ->
        val (number, title) = match.destructured
        return BookTags(title.trim(), series = folder, number = normalizeNumber(number), year = year)
    }
    val (before, number) = NUMBER_AT_END.matchEntire(name)?.destructured ?: return BookTags(name, year = year)
    val series = before.trim().ifEmpty { folder }
    // Comics are also called like years.
    if (series == null || (before.isNotBlank() && number.toIntOrNull() in 1900..2100)) return BookTags(name, year = year)
    return BookTags(series = series, number = normalizeNumber(number), year = year)
}

/** The name without the parts in brackets, and the year in them. */
private fun clean(name: String): Pair<String, Int?> {
    val text = name.replace('_', ' ').trim()
    val year = YEAR.find(text)?.run { groupValues[1].toInt() }
    return text.replace(BRACKETS, " ").trim().ifEmpty { text } to year
}
