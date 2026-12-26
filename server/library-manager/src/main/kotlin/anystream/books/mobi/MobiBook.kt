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
package anystream.books.mobi

import java.nio.charset.Charset
import java.util.SortedMap

/** The markup of a book after its links were changed to the names of files. */
internal class MobiBook(
    val chapters: List<ByteArray>,
    /** Styles and drawings by their names. */
    val files: Map<String, ByteArray>,
    val contents: List<ContentsLine>,
)

/** A line in the table of contents. */
internal class ContentsLine(
    val title: String,
    val chapter: Int,
    /** Null for the start of the chapter. */
    val anchor: String?,
    val level: Int,
)

internal fun chapterName(index: Int) = "part${(index + 1).toString().padStart(4, '0')}.xhtml"

/*
 * Positions in a book count bytes, so its markup is a text with one letter for each byte until its links are changed.
 * Everything that is looked for is the same in both encodings.
 */

internal fun ByteArray.toMarkup() = String(this, Charsets.ISO_8859_1)

internal fun String.toUtf8(charset: Charset): ByteArray {
    val bytes = toByteArray(Charsets.ISO_8859_1)
    return if (charset == Charsets.UTF_8) bytes else String(bytes, charset).encodeToByteArray()
}

/** No tag is longer, unless the file is damaged. */
private const val MAX_TAG_LENGTH = 2_000

/** The start of the tag or letter that [position] is in. */
internal fun CharSequence.startOf(position: Int): Int {
    var at = position.coerceIn(0, length)
    while (at in 1..<length && this[at] in '\u0080'..'\u00BF') at--
    for (index in at - 1 downTo maxOf(0, at - MAX_TAG_LENGTH)) {
        if (this[index] == '>') break
        if (this[index] == '<') return index
    }
    return at
}

/** The start tag at [position], null when there is something else. */
internal fun CharSequence.tagAt(position: Int): String? {
    if (position + 1 >= length || this[position] != '<' || this[position + 1] !in 'A'..'z') return null
    for (index in position + 1 until minOf(length, position + MAX_TAG_LENGTH)) {
        if (this[index] == '>') return substring(position, index + 1)
    }
    return null
}

/** The [range] of a text with each of the [additions] at its position. */
internal fun String.withInsertions(
    additions: SortedMap<Int, String>,
    range: IntRange = indices,
): String =
    buildString {
        var from = range.first
        additions.forEach { (at, addition) ->
            append(this@withInsertions, from, at).append(addition)
            from = at
        }
        append(this@withInsertions, from, range.last + 1)
    }

private val SPACES = Regex("\\s+")
private const val MAX_TITLE_LENGTH = 500
private const val MAX_LEVEL = 10

/** Where a line of the table of contents leads to. */
internal class ContentsTarget(
    val title: String?,
    val position: Int,
    val level: Int,
)

/** The lines of the index at [record], whose texts are in the [charset] of the book. */
internal fun readContents(
    records: PalmDatabase,
    record: Int?,
    charset: Charset,
    findPosition: (IndexEntry) -> Int?,
): List<ContentsTarget> {
    val index = MobiIndex.read(records, record ?: return emptyList())
    return index.entries
        .mapNotNull { entry ->
            val title = entry[3]?.let(index::textAt)?.let { toTitle(String(it, charset)) }
            ContentsTarget(title, findPosition(entry) ?: return@mapNotNull null, (entry[4] ?: 0).coerceIn(0, MAX_LEVEL))
        }
        // All chapters come first in the index and their parts after them.
        .sortedWith(compareBy(ContentsTarget::position, ContentsTarget::level))
}

internal fun toTitle(text: String): String? =
    unescape(text)
        .replace(SPACES, " ")
        .trim()
        .take(MAX_TITLE_LENGTH)
        .ifEmpty { null }
