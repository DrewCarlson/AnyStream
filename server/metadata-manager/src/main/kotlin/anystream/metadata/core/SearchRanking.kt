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

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.text.Normalizer
import kotlin.math.abs

private val LAST_NUMBER = Regex("""^(.*\S)\s+([23])$""")

/** Worse than any wrong year, which file names often have. */
private const val UNRELATED = 10

/** How many results are loaded to look at their other titles. */
private const val MAX_LOADED = 3

private const val MIN_SERIES_WORDS = 3

private val COMBINING_MARKS = Regex("\\p{M}+")

/** The result that fits [title] and [year] best, preferring the order of the provider. */
fun <T> List<T>.bestMatch(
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
    val hasExactMatch = any { result ->
        val found = yearOf(result)
        val isYearLikely = year == null || (found != null && abs(found - year) <= 1)
        distance(result) == 0 || (isYearLikely && titleDistance(title, titleOf(result).orEmpty()) == 0)
    }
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

/**
 * The result that is also called [title], as "Chûshingura" is "47 Samurai" in some countries, unless another one fits as well.
 * Results don't have these names, so the likeliest are loaded when none of them is called [title] itself.
 */
internal suspend fun <T, D : Any> List<T>.findByOtherTitle(
    title: String,
    year: Int?,
    titleOf: (T) -> String?,
    yearOf: (T) -> Int?,
    load: suspend (T) -> D?,
    otherTitlesOf: (D) -> List<String>,
): D? {
    fun distance(result: T): Int = titleDistance(title, titleOf(result).orEmpty())

    fun isOfYear(result: T): Boolean = yearOf(result) == year

    val hasYearInTitle = year != null && any { titleDistance("$title $year", titleOf(it).orEmpty()) == 0 }
    val likely = filter { result ->
        val found = yearOf(result)
        year == null || (found != null && abs(found - year) <= 1)
    }
    if (hasYearInTitle || likely.any { distance(it) == 0 }) return null
    // "Kill Bill" of 2004 is the second volume, also when only the one of 2003 has this name.
    val hasLongerTitle = likely.any { isOfYear(it) && distance(it) < UNRELATED }
    val named = mutableListOf<D>()
    var failure: Exception? = null
    for (result in likely.filter { isOfYear(it) || !hasLongerTitle }.sortedBy { yearDistance(year, yearOf(it)) }.take(MAX_LOADED)) {
        val details = try {
            load(result)
        } catch (e: Exception) {
            currentCoroutineContext().ensureActive()
            failure = failure ?: e
            null
        }
        if (details == null || otherTitlesOf(details).none { titleDistance(title, it) == 0 }) continue
        if (year != null) return details
        named += details
    }
    // The one that couldn't be loaded may be the right one, so it is better to try again than to take an unrelated title.
    if (named.isEmpty() && likely.none { distance(it) < UNRELATED }) failure?.let { throw it }
    return named.singleOrNull().takeIf { failure == null }
}

/** "Alien³" is called "Alien 3" in the names of files, but isn't found by that. Null when [title] doesn't end in such a number. */
internal fun withSuperscript(title: String): String? =
    LAST_NUMBER.matchEntire(title.trim())?.let { match ->
        match.groupValues[1] + if (match.groupValues[2] == "2") "²" else "³"
    }

/** Whether both titles are the same apart from their spelling. */
internal fun hasSameWords(
    title: String,
    other: String,
): Boolean = titleDistance(title, other) == 0

/** Whether one of the titles has all words of the other one. */
internal fun hasSimilarWords(
    title: String,
    other: String,
): Boolean = titleDistance(title, other) < UNRELATED

/** Whether both could be parts of the same series, like "Ghost in the Shell: Arise" and "Ghost in the Shell: SAC_2045". */
internal fun isRelatedName(
    title: String,
    other: String,
): Boolean {
    val names = listOf(title, other).map { it.substringBefore(':') }
    return hasSimilarWords(title, other) || (names.all { it.toWords().size >= MIN_SERIES_WORDS } && hasSameWords(names[0], names[1]))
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

internal fun String.toWords(): List<String> {
    return Normalizer
        .normalize(lowercase().replace("&", " and "), Normalizer.Form.NFKD)
        .replace(COMBINING_MARKS, "")
        .replace("'", "")
        .replace("’", "")
        .split(Regex("[^\\p{L}\\p{N}]+"))
        .filter(String::isNotEmpty)
}
