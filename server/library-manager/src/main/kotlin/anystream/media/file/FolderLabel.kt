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

import anystream.models.ExtraType
import java.text.Normalizer

internal enum class FolderKind { SEASON, SPECIALS, OTHER }

/**
 * @property isWholeName False for names like "Season 2 - Asylum", which could be a title too.
 * @property season Null when it is unknown or there are several.
 */
internal data class FolderLabel(
    val kind: FolderKind,
    val isWholeName: Boolean,
    val season: Int? = null,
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
internal val SEASON_PATTERN = SEASON_WORDS.joinToString("|")
private val PART_WORDS = setOf("book", "part", "volume", "vol", "cour")
private val DISC_WORDS = setOf("disc", "disk", "dvd", "cd")
private val SPECIALS = setOf("specials", "extras")
private val OTHER_NAMES = setOf("miniseries", "bonus", "featurettes")

/** Folders with videos that are neither movies nor episodes, by the letters of their name. */
private val EXTRAS = mapOf(
    "extra" to ExtraType.OTHER,
    "extras" to ExtraType.OTHER,
    "bonus" to ExtraType.OTHER,
    "bonusfeatures" to ExtraType.OTHER,
    "specialfeatures" to ExtraType.OTHER,
    "other" to ExtraType.OTHER,
    "featurette" to ExtraType.FEATURETTE,
    "featurettes" to ExtraType.FEATURETTE,
    "trailer" to ExtraType.TRAILER,
    "trailers" to ExtraType.TRAILER,
    "behindthescenes" to ExtraType.BEHIND_THE_SCENES,
    "deleted" to ExtraType.DELETED_SCENE,
    "deletedscene" to ExtraType.DELETED_SCENE,
    "deletedscenes" to ExtraType.DELETED_SCENE,
    "interview" to ExtraType.INTERVIEW,
    "interviews" to ExtraType.INTERVIEW,
    "scene" to ExtraType.SCENE,
    "scenes" to ExtraType.SCENE,
    "short" to ExtraType.SHORT,
    "shorts" to ExtraType.SHORT,
    "sample" to ExtraType.SAMPLE,
    "samples" to ExtraType.SAMPLE,
)

/** One to ten in several languages. */
private val ORDINALS = listOf(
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

private val WEB_START = Regex("""^web[ ._]+""", RegexOption.IGNORE_CASE)
private val YEAR_START = Regex("""^[(\[]\d{4}[)\]]""")

/** Splits "1-2" and "disc2", but not "s01". */
private val NUMBER_START = Regex("""-|(?<=\p{L}{2})(?=\d)""")
private val NUMBER_SUFFIX = Regex("""(?<=^\d{1,2})(?:st|nd|rd|th)$""")
private val WORD_SEPARATOR = Regex("""[\s._]+""")

/** The season tag of names like "Dark Season 1" and "Dark - Staffel 1". */
private val SEASON_SUFFIX = Regex(
    """(?<=[\p{L}\d)])[\s._-]+(?:$SEASON_PATTERN)[\s._-]*\d{1,2}(?!\d).*$""",
    RegexOption.IGNORE_CASE,
)

/** The season behind a title, like in "Dark S02 1080p" and "Dark Season 2", but not in "Dark S01-S03". */
private val SEASON_IN_NAME = Regex(
    """(?<=[\s._)\]])(?<!\d\s?-\s)(?:s|(?:$SEASON_PATTERN)[\s._-]*)(\d{1,2})(?!\d|\s*-\s*s?\d)""",
    RegexOption.IGNORE_CASE,
)

/** Groups and descriptions like "[SubsPlease]" and "(BD 1080p)", but no years. */
private val BRACKETED_TAG = Regex(
    """\[(?!\d{4}])[^]]*]|\([^)]*(?:\b\d{3,4}[pi]\b|\bbd|blu-?ray|\d\s*[-~]\s*\d)[^)]*\)""",
    RegexOption.IGNORE_CASE,
)

/**
 * Tells what a folder is called when its name isn't the title of a show, like "Season 1", "S01.1080p",
 * "Disc 2" or "1080p". A bare number is only a season when it is the [season] of the file, or that is unknown.
 * Files with a date have their year as the season.
 */
internal fun folderLabel(
    name: String,
    season: Int?,
): FolderLabel? {
    // "Web Therapy" is a show, "WEB 1080p" isn't.
    WEB_START.find(name)?.let { web ->
        val rest = name.substring(web.range.last + 1)
        val isTitle =
            YEAR_START.containsMatchIn(rest) || (rest.firstOrNull()?.isLetterOrDigit() == true && folderLabel(rest, season) == null)
        if (isTitle) return null
    }
    val words = Normalizer
        .normalize(name, Normalizer.Form.NFC)
        .lowercase()
        .replace(BRACKETS, " ")
        .split(WORD_SEPARATOR)
        .filter(String::isNotEmpty)
        .takeWhile { SEASON_NUMBER.matchesAt(it, 0) || !isQuality(it) }
        .flatMap { it.split(NUMBER_START) }
        .map { it.replace(NUMBER_SUFFIX, "") }
        .filter(String::isNotEmpty)
    if (words.isEmpty()) return FolderLabel(FolderKind.OTHER, isWholeName = true)
    if (words.size == 1) {
        val number = words[0].toIntOrNull()
        when {
            number != null && if (season == null) words[0].length <= 2 else number == season -> {
                return FolderLabel(FolderKind.SEASON, isWholeName = true, number)
            }

            words[0] in SPECIALS -> {
                return FolderLabel(FolderKind.SPECIALS, isWholeName = true, season = 0.takeIf { words[0] == "specials" })
            }

            words[0] in OTHER_NAMES -> {
                return FolderLabel(FolderKind.OTHER, isWholeName = true)
            }
        }
    }
    // "Season 2024" of a daily show.
    val isYear = words.size > 1 && words[0] in SEASON_WORDS && words[1].length == 4 && words[1].all(Char::isDigit)
    val isNumbered = isYear || SEASON_NUMBER.matches(words[0]) ||
        (words.size > 1 && isWord(words[0]) && isNumber(words[1])) ||
        // "24 Season 1" is a season of a show.
        (words.size > 1 && isNumber(words[0]) && words[1] in SEASON_WORDS && words.drop(2).none(::isNumber))
    if (!isNumbered) return null
    return FolderLabel(
        kind = if (words[0] in DISC_WORDS) FolderKind.OTHER else FolderKind.SEASON,
        isWholeName = words.drop(if (isYear) 2 else 0).all { isWord(it) || isNumber(it) || SEASON_NUMBER.matches(it) },
        season = words.mapNotNull(::readNumber).takeIf { words[0] !in DISC_WORDS }?.singleOrNull(),
    )
}

/** The season of folders like "Dark S02 1080p", whose name starts with the title. */
internal fun seasonBehindTitle(name: String): Int? =
    SEASON_IN_NAME
        .find(name)
        ?.groupValues
        ?.get(1)
        ?.toInt()

/** Null for all other folders. */
internal fun extrasFolderType(name: String): ExtraType? =
    EXTRAS[name.trim().lowercase().filterNot { it == ' ' || it == '-' || it == '_' || it == '.' }]

/** Like [parseReleaseName], without the season in names of season packs. */
internal fun parseShowName(name: String): ReleaseName {
    val normalized = Normalizer.normalize(name, Normalizer.Form.NFC)
    val untagged = BRACKETED_TAG.replace(normalized, " ").trim()
    val release = parseReleaseName(untagged.ifEmpty { normalized })
    val title = release.title.replace(SEASON_SUFFIX, "")
    // The year behind a season is the one of the season.
    return if (title == release.title) release else ReleaseName(title, null)
}

private fun isWord(word: String): Boolean = word in SEASON_WORDS || word in PART_WORDS || word in DISC_WORDS

private fun isNumber(word: String): Boolean = word in ORDINALS || (word.length <= 2 && word.all(Char::isDigit))

private fun readNumber(word: String): Int? =
    word.removePrefix("s").toIntOrNull() ?: ORDINALS.indexOf(word).takeIf { it >= 0 }?.let { it % 10 + 1 }

internal fun isQuality(word: String): Boolean = word == "4k" || word == "web" || RELEASE_TAG.matches(word)
