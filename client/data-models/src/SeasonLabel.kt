/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.models

private const val SEASON_WORDS =
    "season|series|staffel|saison|temporada|stagione|sezon[ay]?|série|serie|évad|сезон|シーズン|シリーズ|期|季|시즌|기"
private val NUMBER_WORDS = listOf("one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten")
private val ORDINALS = listOf("first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth", "ninth", "tenth")
private const val KANJI_NUMBERS = "一二三四五六七八九十"

/** The number of any season, before or after the word. */
private val SEASON_NUMBER =
    """(?:$SEASON_WORDS)[\s\u00A0.:#-]*(\d{1,4})(?!\d)|(?<!\d)(\d{1,4})(?:\.|st|nd|rd|th|e|ª|º)?[\s\u00A0]*(?:$SEASON_WORDS)(?!\p{L})"""
        .toRegex(RegexOption.IGNORE_CASE)

/**
 * How a season is shown, like "Season 2", or "Season 17 · Thousand-Year Blood War" when its [name] doesn't tell the [number].
 * It's only to be shown. Titles are stored, matched and edited without the number.
 */
fun seasonLabel(
    number: Int,
    name: String? = null,
): String {
    val shown = name?.trim().orEmpty()
    return when {
        shown.isEmpty() -> if (number == 0) "Specials" else "Season $number"
        number == 0 || shown.tellsSeason(number) -> shown
        else -> "Season $number · $shown"
    }
}

val TvSeason.label: String get() = seasonLabel(seasonNumber, name)

/** Like "2", "Season 02", "Staffel 2: Name", "2nd Season" or "Season Two", but not "Class of 1984" for other seasons. */
private fun String.tellsSeason(number: Int): Boolean {
    val text = map { if (it in '０'..'９') '0' + (it - '０') else it }.joinToString("")
    // "Season 1 Part 2" isn't season 2.
    val named = SEASON_NUMBER
        .findAll(text)
        .mapNotNull { match ->
            match.groupValues
                .drop(1)
                .firstOrNull(String::isNotEmpty)
                ?.toInt()
        }.toList()
    if (named.isNotEmpty() && number !in named) return false
    val digits = "0*$number"
    // Not the start of a longer number, like in "Version 2.5".
    val afterWord = """\p{L}[\s\u00A0.:#-]*$digits(?![0-9A-Za-z])(?![.,][0-9])"""
    val beforeWord = """(?:^|[^0-9])$digits(?:\.|st|nd|rd|th|e|ª|º)?[\s\u00A0]*(?:$SEASON_WORDS)(?!\p{L})"""
    val spelledOut = NUMBER_WORDS.getOrNull(number - 1)?.let { """(?:$SEASON_WORDS)\s+$it(?!\p{L})""" }
    val ordinal = ORDINALS.getOrNull(number - 1)?.let { """(?:^|\P{L})$it\s+(?:$SEASON_WORDS)(?!\p{L})""" }
    val kanji = KANJI_NUMBERS.getOrNull(number - 1)?.let { """(?:^|[^$KANJI_NUMBERS])$it\s*(?:シーズン|シリーズ|期|季)(?!\p{L})""" }
    return listOfNotNull("^$digits$", afterWord, beforeWord, spelledOut, ordinal, kanji)
        .any { it.toRegex(RegexOption.IGNORE_CASE).containsMatchIn(text) }
}
