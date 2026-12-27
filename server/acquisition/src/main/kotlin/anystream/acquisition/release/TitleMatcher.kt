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
package anystream.acquisition.release

import java.text.Normalizer

/** The names and years of a title of the server. */
data class KnownTitle(
    /** The title, the original one and all others it's known by. */
    val names: Set<String>,
    val isShow: Boolean,
    /** Of the release, or of the first episode. */
    val year: Int? = null,
    /** Other years with a release, since festivals and other countries can have an earlier or later one. */
    val otherYears: Set<Int> = emptySet(),
    /** Where it's from, as ISO 3166-1 codes. Shows with the same title are often told apart by them. Empty when nobody knows. */
    val countries: Set<String> = emptySet(),
    /** Names of single seasons, which releases of anime use instead of a number. */
    val seasonNames: Map<String, Int> = emptyMap(),
)

/**
 * Compares releases with the [wanted] title. Only the whole title counts, a part of it is another one.
 *
 * @param others All other titles that the server knows and that can have the same name.
 */
class TitleMatcher(
    private val wanted: KnownTitle,
    others: Collection<KnownTitle> = emptyList(),
) {
    private val names = TitleKeys(wanted)
    private val namesakes = others.map { it to TitleKeys(it) }

    fun match(release: ReleaseName): TitleMatch {
        val written = release.writtenTitles(wanted.isShow)
        val fitting = written.filter { names.fits(it) }
        if (fitting.isEmpty()) return TitleMatch.OTHER_TITLE
        val sameNamed = namesakes
            .filter { (title, keys) -> release.writtenTitles(title.isShow).any(keys::fits) }
            .map { it.first }

        // "Winter 1984" is a movie of that year, or one that has it in its title.
        val canBeOther = fitting.all { it.year != null } && namesakes.any { (title, keys) ->
            release.writtenTitles(title.isShow).any { it.isYearInTitle && keys.fits(it) }
        }
        val matches = fitting
            .map { title ->
                val match = matchYear(title, sameNamed)
                // It can be the show of the other country, unless the year says that it isn't.
                if (match == TitleMatch.EXACT && title.year == null && names.hasUnknownCountry(title.text)) TitleMatch.UNCERTAIN else match
            }.toSet()
        val match = matches.firstOrNull { it == TitleMatch.EXACT } ?: matches.firstOrNull { it == TitleMatch.UNCERTAIN } ?: matches.first()
        // The language of the release can also be the last word of a longer title.
        val canBeLongerTitle = ReleasePart.TITLE in release.unclear && fitting.any { it.isFirst }
        return if (match == TitleMatch.EXACT && (canBeOther || canBeLongerTitle)) TitleMatch.UNCERTAIN else match
    }

    /** Whether the title has a country behind it. Then there is another show with the same title, but maybe only on the sites. */
    fun hasCountry(release: ReleaseName): Boolean =
        wanted.isShow && release.writtenTitles(isShow = true).any { names.hasAnyCountry(it.text) }

    /** The season that the title of the [release] is the name of. */
    fun findSeason(release: ReleaseName): Int? = release.titles.firstNotNullOfOrNull { names.seasonOf(it) }

    private fun matchYear(
        written: WrittenTitle,
        sameNamed: List<KnownTitle>,
    ): TitleMatch {
        val year = written.year
        if (year == null) return if (sameNamed.isEmpty()) TitleMatch.EXACT else TitleMatch.UNCERTAIN
        return when {
            year == wanted.year -> {
                if (sameNamed.any { it.year == year }) TitleMatch.UNCERTAIN else TitleMatch.EXACT
            }

            sameNamed.any { it.year == year } -> {
                TitleMatch.OTHER_YEAR
            }

            year in wanted.otherYears -> {
                if (sameNamed.any { year in it.otherYears }) TitleMatch.UNCERTAIN else TitleMatch.EXACT
            }

            // Nothing to compare it with.
            wanted.year == null && wanted.otherYears.isEmpty() -> {
                TitleMatch.UNCERTAIN
            }

            else -> {
                TitleMatch.OTHER_YEAR
            }
        }
    }
}

private class WrittenTitle(
    val text: String,
    val year: Int?,
    /** Whether it's the most likely title of the name. */
    val isFirst: Boolean = false,
    val isYearInTitle: Boolean = false,
)

/** Everything that the name can say about the title of a show or a movie. */
private fun ReleaseName.writtenTitles(isShow: Boolean): List<WrittenTitle> {
    val possible = when {
        isShow || episodes == null -> titles

        // "Title Part One" is a movie as well, but then the part belongs to the title.
        ReleasePart.EPISODES in unclear && (episodes is ReleaseEpisodes.Parts || episodes is ReleaseEpisodes.Numbers) -> titles.drop(1)

        else -> emptyList()
    }
    val withYear = possible.map { WrittenTitle(it, year, isFirst = it == titles.first()) }
    if (year == null) return withYear
    // The number can also be part of the title, like in "Winter 1984".
    return withYear + possible.map { WrittenTitle("$it $year", year = null, isYearInTitle = true) }
}

private class TitleKeys(
    private val title: KnownTitle,
) {
    private val nameKeys = title.names.flatMap(::titleKeys).toSet()
    private val countries = title.countries.map { if (it == "GB") "UK" else it }.toSet()
    private val seasons = buildMap<String, Int> {
        for ((name, season) in title.seasonNames) {
            for (key in titleKeys(name)) if (key !in nameKeys) put(key, season)
        }
    }

    fun fits(written: WrittenTitle): Boolean = hasKeyOf(written.text) || hasCountry(written.text) || hasUnknownCountry(written.text)

    private fun hasCountry(text: String): Boolean = hasAnyCountry(text) && text.substringAfterLast(' ') in countries

    /** Whether nobody can tell if it's the right one. */
    fun hasUnknownCountry(text: String): Boolean = title.isShow && countries.isEmpty() && !hasKeyOf(text) && hasAnyCountry(text)

    /** Whether the title has a country behind it, like in "Title US". */
    fun hasAnyCountry(text: String): Boolean = text.substringAfterLast(' ') in TITLE_COUNTRIES && hasKeyOf(text.substringBeforeLast(' '))

    fun seasonOf(title: String): Int? = titleKeys(title).firstNotNullOfOrNull { seasons[it] }

    private fun hasKeyOf(title: String): Boolean = titleKeys(title).any { it in nameKeys || it in seasons }
}

private val WORD_SEPARATOR = Regex("""[^\p{L}\p{N}%]+""")
private val APOSTROPHE = Regex("""['’`´]""")
private val ACCENT = Regex("""\p{M}+""")
private val INITIALS = Regex("""(?<![\p{L}\p{N}])(?:\p{L}\.){2,}\p{L}?(?![\p{L}\p{N}])""")

/** Letters that don't consist of another one and an accent. */
private val SPECIAL_LETTERS = mapOf(
    'ß' to "ss",
    'æ' to "ae",
    'œ' to "oe",
    'ø' to "o",
    'ł' to "l",
    'đ' to "d",
    'ð' to "d",
    'þ' to "th",
    'ı' to "i",
)
private val UMLAUTS = mapOf('ä' to "ae", 'ö' to "oe", 'ü' to "ue", 'å' to "aa", 'ø' to "oe")

/** One is left out, as it's a word of many titles, and nobody writes the first part with it. */
private val ROMAN_NUMERALS = mapOf(
    "ii" to "2",
    "iii" to "3",
    "iv" to "4",
    "v" to "5",
    "vi" to "6",
    "vii" to "7",
    "viii" to "8",
    "ix" to "9",
    "x" to "10",
    "xi" to "11",
    "xii" to "12",
    "xiii" to "13",
    "xiv" to "14",
    "xv" to "15",
)
private val NUMBERS = mapOf(
    "i" to "1",
    "one" to "1",
    "two" to "2",
    "three" to "3",
    "four" to "4",
    "five" to "5",
    "six" to "6",
    "seven" to "7",
    "eight" to "8",
    "nine" to "9",
    "ten" to "10",
)
private val NUMBERED = setOf("part", "chapter", "volume", "vol", "episode")
private val CONNECTING_WORDS = setOf("and", "&")

/**
 * What is left of a [title] when everything is removed that releases write in another way: case, accents, punctuation, "and",
 * and Roman numerals. Two titles are the same when they share a key. There are two for umlauts, which become "ae" or "a".
 */
internal fun titleKeys(title: String): Set<String> {
    val lowercase = Normalizer.normalize(title, Normalizer.Form.NFC).lowercase()
    return setOf(titleKey(lowercase), titleKey(lowercase.replaceLetters(UMLAUTS))).filterTo(mutableSetOf(), String::isNotEmpty)
}

private val LATIN_ACCENT = Regex("(?<=\\p{IsLatin})\\p{M}+")
private val NO_SEARCH_TEXT = Regex("[^\\p{L}\\p{M}\\p{N}]+")

/** The [title] in the way in which sites find it: without accents and punctuation. Letters of other scripts stay as they are. */
internal fun searchText(title: String): String {
    val lowercase = Normalizer.normalize(title, Normalizer.Form.NFC).lowercase()
    val plain = Normalizer
        .normalize(lowercase.replaceLetters(SPECIAL_LETTERS), Normalizer.Form.NFD)
        .replace(LATIN_ACCENT, "")
    return Normalizer
        .normalize(plain, Normalizer.Form.NFC)
        .replace(APOSTROPHE, "")
        .replace("&", " and ")
        .replace(NO_SEARCH_TEXT, " ")
        .trim()
}

private fun titleKey(lowercase: String): String {
    val text = Normalizer
        .normalize(lowercase.replaceLetters(SPECIAL_LETTERS), Normalizer.Form.NFKD)
        .replace(ACCENT, "")
        .replace(INITIALS) { it.value.replace(".", "") }
        .replace(APOSTROPHE, "")
        .replace("%", " percent ")
    val words = text.split(WORD_SEPARATOR).filter { it.isNotEmpty() && it !in CONNECTING_WORDS }
    return words
        .mapIndexed { index, word ->
            val isNumbered = words.getOrNull(index - 1) in NUMBERED
            when {
                index == 0 -> word
                isNumbered && word in NUMBERS -> NUMBERS.getValue(word)
                else -> ROMAN_NUMERALS[word] ?: word
            }
        }.joinToString("")
        // A title that is only "And" keeps it.
        .ifEmpty { text.filter(Char::isLetterOrDigit) }
}

private fun String.replaceLetters(letters: Map<Char, String>): String {
    if (none { it in letters }) return this
    return buildString { for (char in this@replaceLetters) append(letters[char] ?: char) }
}
