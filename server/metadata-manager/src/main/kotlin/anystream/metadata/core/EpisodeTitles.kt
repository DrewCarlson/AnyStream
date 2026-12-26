/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.metadata.core

import java.text.Normalizer

private const val NUMBER = """(\d{1,2}|one|two|three|four|five|six|i{1,3}|iv|vi?)"""
private val NUMBER_WORDS = mapOf(
    "one" to 1,
    "two" to 2,
    "three" to 3,
    "four" to 4,
    "five" to 5,
    "six" to 6,
    "i" to 1,
    "ii" to 2,
    "iii" to 3,
    "iv" to 4,
    "v" to 5,
    "vi" to 6,
)

/** "Part 1", "(1)", "Pt. II" and "(1 of 2)". */
private val PART = Regex(
    """[(\[]?\b(?:part|pt|teil)\b\.?\s*$NUMBER\b(?:\s*(?:of|/)\s*\w+)?[)\]]?|[(\[]$NUMBER(?:\s*(?:of|/)\s*\w+)?[)\]]""",
    RegexOption.IGNORE_CASE,
)

/** "Parts 1 & 2" and "(1-2)". */
private val PARTS = Regex(
    """[(\[]?\b(?:parts?|pts?)\b\.?\s*$NUMBER\s*(?:-|&|and|\+|,)\s*$NUMBER\b[)\]]?|[(\[]$NUMBER\s*(?:-|&|and|\+|,)\s*$NUMBER[)\]]""",
    RegexOption.IGNORE_CASE,
)

/** Titles that only number the episode, or stand for one that isn't known yet. */
private val GENERIC = Regex(
    """(?:(?:episode|ep|épisode|episodio|episódio|folge|capitulo|capítulo|chapter|chapitre|kapitel|part|teil|серия|day|show|""" +
        """special|week)[\s.#:-]*)?(?:\d+|one|two|three|four|five|six|seven|eight|nine|ten)?|第?\s*\d+\s*[話话集回화]|""" +
        """tb[ad]|untitled|unknown|no title|title""",
    RegexOption.IGNORE_CASE,
)
private val AND = Regex("""\band\b""", RegexOption.IGNORE_CASE)
private val SLASH = Regex("""\s*[+/;]\s*""")
private val TITLE_SEPARATOR = Regex("""\s*(?:\+|/|;|&|,|\band\b| - )\s*""", RegexOption.IGNORE_CASE)

/**
 * What the names of the same episode have in common, however they are spelled: "The Trial, Part 1" and "The Trial (1)" are
 * the same, as are "Café & Bar" and "Cafe and Bar". Null for titles that don't tell which episode it is, like "Episode 12".
 */
fun episodeTitleKey(title: String?): String? {
    val text = Normalizer.normalize(title ?: return null, Normalizer.Form.NFKC).trim()
    if (text.isEmpty() || GENERIC.matches(text)) return null
    val part = PART.find(text)?.takeIf { it.range.first > 0 }
    val key = if (part == null) {
        text.lettersAndDigits()
    } else {
        text.replaceRange(part.range, " ").lettersAndDigits() + part.groupValues
            .drop(1)
            .first(String::isNotEmpty)
            .toNumber()
    }
    return key.takeIf { it.length > 1 && !it.all(Char::isDigit) }
}

/** The keys of the episodes that a [title] like "The Trial (1-2)" or "The Trial + The Verdict" can stand for, the likeliest first. */
fun episodeTitleKeys(title: String?): List<List<String>> {
    val text = Normalizer.normalize(title ?: return emptyList(), Normalizer.Form.NFKC).trim()
    val parts = PARTS.find(text)?.let { match ->
        val (first, last) = match.groupValues
            .drop(1)
            .filter(String::isNotEmpty)
            .map { it.toNumber() }
        val name = text.replaceRange(match.range, " ").lettersAndDigits()
        (first..last).map { "$name$it" }.takeIf { name.isNotEmpty() && it.size > 1 }
    }
    // "Lost & Found (1) / Lost & Found (2)" are only two titles.
    val titles = listOf(SLASH, TITLE_SEPARATOR).mapNotNull { separator ->
        separator
            .split(text)
            .filter(String::isNotEmpty)
            .map { episodeTitleKey(it) }
            .takeIf { it.size > 1 && null !in it }
            ?.filterNotNull()
    }
    return (listOfNotNull(parts) + titles).distinct()
}

private fun String.toNumber(): Int = NUMBER_WORDS[lowercase()] ?: toInt()

private fun String.lettersAndDigits(): String {
    val text = Normalizer.normalize(this, Normalizer.Form.NFKD).lowercase()
    return text.replace(AND, "").filter(Char::isLetterOrDigit).ifEmpty { text.filter(Char::isLetterOrDigit) }
}
