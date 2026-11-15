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
package anystream.metadata.core

import java.text.Normalizer
import kotlin.math.abs

/** Worse than any wrong year, which file names often have. */
private const val UNRELATED = 10

private val COMBINING_MARKS = Regex("\\p{M}+")

/** The result that fits [title] and [year] best, preferring the order of the provider. */
internal fun <T> List<T>.bestMatch(
    title: String,
    year: Int?,
    titleOf: (T) -> String?,
    yearOf: (T) -> Int?,
): T? {
    fun distance(result: T): Int {
        val found = titleOf(result).orEmpty()
        // The year in "Wonder.Woman.1984" belongs to its title.
        if (year != null && titleDistance("$title $year", found) == 0) return 0
        return titleDistance(title, found) + yearDistance(year, yearOf(result))
    }

    val first = firstOrNull() ?: return null
    // Files are often named by the original title, which providers find but don't return.
    val hasExactMatch = any { if (year == null) titleDistance(title, titleOf(it).orEmpty()) == 0 else distance(it) == 0 }
    val isFirstLikely = year == null || yearOf(first) == year
    return if (isFirstLikely && !hasExactMatch) first else minBy(::distance)
}

/**
 * Like [bestMatch], but looks for titles that end in [year], as in "Godzilla.2000",
 * when nothing else fits.
 */
internal suspend fun <T> findBestMatch(
    title: String,
    year: Int?,
    titleOf: (T) -> String?,
    yearOf: (T) -> Int?,
    search: suspend (query: String) -> List<T>,
): T? {
    val results = search(title)
    val best = results.bestMatch(title, year, titleOf, yearOf)
    if (year == null) return best
    val foundYear = best?.let(yearOf)
    val isExact = best != null && titleDistance(title, titleOf(best).orEmpty()) == 0
    val hasYearInTitle = best != null && titleDistance("$title $year", titleOf(best).orEmpty()) == 0
    if (hasYearInTitle || foundYear == year || (isExact && foundYear != null && abs(foundYear - year) <= 1)) return best
    val yearWords = setOf("$year", "${year % 100}")
    return search("$title $year").firstOrNull()?.takeIf { titleOf(it).orEmpty().toWords().any(yearWords::contains) } ?: best
}

private fun titleDistance(
    expected: String,
    actual: String,
): Int {
    val expectedWords = expected.toWords()
    val actualWords = actual.toWords()
    return when {
        // Joined, as "Spider-Man" is also written "Spiderman".
        expectedWords.joinToString("") == actualWords.joinToString("") -> 0

        expectedWords.isEmpty() || actualWords.isEmpty() -> UNRELATED

        actualWords.containsAll(expectedWords) || expectedWords.containsAll(actualWords) -> 2

        else -> UNRELATED
    }
}

/** Release years differ by one between countries and festivals. */
private fun yearDistance(
    expected: Int?,
    actual: Int?,
): Int {
    return when {
        expected == null || actual == null -> 2

        expected == actual -> 0

        // No better than a longer title of the right year.
        abs(expected - actual) == 1 -> 2

        else -> 5
    }
}

private fun String.toWords(): List<String> {
    return Normalizer
        .normalize(lowercase().replace("&", " and "), Normalizer.Form.NFD)
        .replace(COMBINING_MARKS, "")
        .replace("'", "")
        .replace("’", "")
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter(String::isNotEmpty)
}
