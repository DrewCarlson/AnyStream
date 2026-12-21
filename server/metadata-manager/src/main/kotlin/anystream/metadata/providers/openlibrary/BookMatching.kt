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
package anystream.metadata.providers.openlibrary

import anystream.metadata.core.toWords

private val SUBTITLE_START = Regex("\\s*[:(\\[]|\\s+-\\s")
private val ARTICLES = setOf("the", "a", "an")

/** The part that shops and libraries agree on, `Dune` for `Dune (Dune Chronicles, Book 1)`. */
internal fun mainTitle(title: String): String = title.split(SUBTITLE_START, limit = 2).first().ifBlank { title }

private fun String.toTitleKey(): String {
    val words = toWords()
    return words.drop(if (words.size > 1 && words.first() in ARTICLES) 1 else 0).joinToString("")
}

internal fun isSameTitle(
    expected: String,
    found: String,
): Boolean {
    if (expected.toTitleKey().isEmpty()) return false
    if (expected.toTitleKey() == found.toTitleKey()) return true
    val hasSubtitle = mainTitle(expected) != expected
    val foundHasSubtitle = mainTitle(found) != found
    // Two parts of a series only differ in it.
    return hasSubtitle != foundHasSubtitle && mainTitle(expected).toTitleKey() == mainTitle(found).toTitleKey()
}

/** Names are also written like `Tolkien, John R. R.`, so the last name and the first letter of another one have to fit. */
internal fun isSameAuthor(
    expected: String,
    found: String,
): Boolean {
    val words = expected.toWords()
    val foundWords = found.toWords()
    val lastName = foundWords.lastOrNull { it.length > 1 } ?: return false
    if (lastName !in words) return false
    val initial = foundWords.firstOrNull { it != lastName }?.first() ?: return true
    return (words - lastName).any { it.first() == initial }
}

/** Null unless a work has the same title and author. The one with the most editions is the original. */
internal fun List<FoundWork>.findMatch(
    title: String,
    author: String,
): FoundWork? =
    filter { work -> isSameTitle(title, work.title) && work.authors.any { isSameAuthor(author, it) } }
        .maxWithOrNull(compareBy({ it.title.toTitleKey() == title.toTitleKey() }, FoundWork::editionCount))
