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
package anystream.media.file

import java.text.Normalizer

internal enum class FolderKind { SEASON, SPECIALS, OTHER }

/** @property isWholeName False for names like "Season 2 - Asylum", which could be a title too. */
internal data class FolderLabel(
    val kind: FolderKind,
    val isWholeName: Boolean,
)

private val SEASON_WORDS = setOf(
    "season",
    "series",
    "staffel",
    "saison",
    "temporada",
    "stagione",
    "seizoen",
    "sezon",
    "sezona",
    "sæson",
    "sesong",
    "säsong",
    "kausi",
    "évad",
    "série",
    "сезон",
)
private val PART_WORDS = setOf("book", "part", "volume", "vol", "cour")
private val DISC_WORDS = setOf("disc", "disk", "dvd", "cd")
private val SPECIALS = setOf("specials", "extras")
private val OTHER_NAMES = setOf("miniseries", "bonus", "featurettes")
private val ORDINALS = setOf(
    "one",
    "two",
    "three",
    "four",
    "five",
    "six",
    "seven",
    "eight",
    "nine",
    "ten",
    "first",
    "second",
    "third",
    "fourth",
    "fifth",
    "sixth",
    "seventh",
    "eighth",
    "ninth",
    "tenth",
    "erste",
    "zweite",
    "dritte",
    "vierte",
    "fünfte",
    "sechste",
    "siebte",
    "achte",
    "neunte",
    "zehnte",
)
private val SEASON_NUMBER = Regex("""s\d{1,2}""")
private val BRACKETS = Regex("""(?<=.)[(\[][^)\]]*[)\]]""")

/** Splits "1-2" and "disc2", but not "s01". */
private val NUMBER_START = Regex("""-|(?<=\p{L}{2})(?=\d)""")
private val WORD_SEPARATOR = Regex("""[\s._]+""")

/** The season tag of names like "Dark Season 1" and "Dark - Staffel 1". */
private val SEASON_SUFFIX = Regex(
    """(?<=[\p{L}\d)])[\s._-]+(?:${SEASON_WORDS.joinToString("|")})[\s._-]*\d{1,2}(?!\d).*$""",
    RegexOption.IGNORE_CASE,
)

/**
 * Tells what a folder is called when its name isn't the title of a show, like "Season 1", "S01.1080p",
 * "Disc 2" or "1080p". A bare number is only a season when it is the [season] of the file, or that is unknown.
 */
internal fun folderLabel(
    name: String,
    season: Int?,
): FolderLabel? {
    val words = Normalizer
        .normalize(name, Normalizer.Form.NFC)
        .lowercase()
        .replace(BRACKETS, " ")
        .split(WORD_SEPARATOR)
        .filter(String::isNotEmpty)
        .takeWhile { SEASON_NUMBER.matchesAt(it, 0) || !isQuality(it) }
        .flatMap { it.split(NUMBER_START) }
        .filter(String::isNotEmpty)
    if (words.isEmpty()) return FolderLabel(FolderKind.OTHER, isWholeName = true)
    if (words.size == 1) {
        val number = words[0].takeIf { it.length <= 2 }?.toIntOrNull()
        when {
            number != null && (season == null || number == season) -> return FolderLabel(FolderKind.SEASON, isWholeName = true)
            words[0] in SPECIALS -> return FolderLabel(FolderKind.SPECIALS, isWholeName = true)
            words[0] in OTHER_NAMES -> return FolderLabel(FolderKind.OTHER, isWholeName = true)
        }
    }
    val isNumbered = SEASON_NUMBER.matches(words[0]) ||
        (words.size > 1 && isWord(words[0]) && isNumber(words[1])) ||
        // "24 Season 1" is a season of a show.
        (words.size > 1 && isNumber(words[0]) && words[1] in SEASON_WORDS && words.drop(2).none(::isNumber))
    if (!isNumbered) return null
    return FolderLabel(
        kind = if (words[0] in DISC_WORDS) FolderKind.OTHER else FolderKind.SEASON,
        isWholeName = words.all { isWord(it) || isNumber(it) || SEASON_NUMBER.matches(it) },
    )
}

/** Like [parseReleaseName], without the season in names of season packs. */
internal fun parseShowName(name: String): ReleaseName {
    val release = parseReleaseName(Normalizer.normalize(name, Normalizer.Form.NFC))
    val title = release.title.replace(SEASON_SUFFIX, "")
    // The year behind a season is the one of the season.
    return if (title == release.title) release else ReleaseName(title, null)
}

private fun isWord(word: String): Boolean = word in SEASON_WORDS || word in PART_WORDS || word in DISC_WORDS

private fun isNumber(word: String): Boolean = word in ORDINALS || (word.length <= 2 && word.all(Char::isDigit))

private fun isQuality(word: String): Boolean = word == "4k" || word == "web" || RELEASE_TAG.matches(word)
