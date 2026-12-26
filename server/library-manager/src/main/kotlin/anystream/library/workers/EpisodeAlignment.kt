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
package anystream.library.workers

import java.text.Normalizer
import kotlin.math.abs
import kotlin.math.ln

/** Titles in other translations usually share this much of their words, unrelated ones hardly ever do. */
internal const val RELATED_WORDS = 0.3

private const val MIN_FUZZY_LENGTH = 5
private const val MIN_PLURAL_LENGTH = 4
private val APOSTROPHES = Regex("['’`]")
private val WORDS = Regex("""[\p{L}\d]+""")

/** Compares titles by their words, of which the rare ones count most. The names of the main characters are in every other title. */
internal class TitleWords(
    titles: List<String?>,
) {
    private val wordsOfTitles = titles.map { wordsOf(it) }
    private val positions = HashMap<String, MutableList<Int>>()

    init {
        wordsOfTitles.forEachIndexed { index, words -> words.forEach { positions.getOrPut(it) { mutableListOf() } += index } }
    }

    private val spellings = positions.keys.filter { it.length >= MIN_FUZZY_LENGTH - 1 }.groupBy { it.first() }
    private val sizes = wordsOfTitles.map { words -> words.sumOf(::weightOf) }

    /** The indexes of all titles that share words with [title], and from 0 to 1 how much. */
    fun compare(title: String?): Map<Int, Double> {
        val words = wordsOf(title).map { word -> if (word in positions) word else findSpelling(word) ?: word }.toSet()
        if (words.isEmpty()) return emptyMap()
        val common = HashMap<Int, Double>()
        for (word in words) {
            val weight = weightOf(word)
            positions[word]?.forEach { common.merge(it, weight, Double::plus) }
        }
        val size = words.sumOf(::weightOf)
        return common.mapValues { (index, weight) -> 2 * weight / (size + sizes[index]) }
    }

    private fun weightOf(word: String): Double = ln(1 + wordsOfTitles.size.coerceAtLeast(10) / (positions[word]?.size ?: 1).toDouble())

    /** Names like "Laboon" and "Laboom", or "Theater" and "Theatre". */
    private fun findSpelling(word: String): String? =
        if (word.length < MIN_FUZZY_LENGTH) null else spellings[word.first()]?.firstOrNull { isSpelling(word, it) }

    private fun isSpelling(
        a: String,
        b: String,
    ): Boolean {
        if (abs(a.length - b.length) > 1 || a.any(Char::isDigit)) return false
        val start = a.commonPrefixWith(b).length
        val end = a.drop(start).commonSuffixWith(b.drop(start)).length
        // Also when two letters are swapped.
        return maxOf(a.length, b.length) - start - end <= 1 ||
            (a.length == b.length && a.length - start - end == 2 && a[start] == b[start + 1] && a[start + 1] == b[start])
    }

    private fun wordsOf(title: String?): Set<String> {
        val text = Normalizer.normalize(title.orEmpty(), Normalizer.Form.NFKD).lowercase()
        return WORDS
            .findAll(text.filter { it.category != CharCategory.NON_SPACING_MARK }.replace(APOSTROPHES, ""))
            .map { it.value }
            // "Gaara's Bond" and "Gaara Bonds".
            .map { if (it.length >= MIN_PLURAL_LENGTH) it.removeSuffix("s") else it }
            .toSet()
    }
}

/**
 * Finds how far the numbers of files are away from the positions of their episodes. A single title can resemble the one of
 * another episode, but not those of all files around it with the same distance.
 */
internal class EpisodeAlignment<T>(
    files: List<Numbered<T>>,
) {
    /** @property similarities How alike the title of a file is to those at the positions in the show. */
    class Numbered<T>(
        val file: T,
        val number: Int,
        val hasTitle: Boolean,
        val similarities: Map<Int, Double>,
    )

    /**
     * @property similarity Of the title of the file itself.
     * @property isEnclosed Whether files with smaller and with larger numbers have the same distance.
     */
    class Aligned(
        val position: Int,
        val similarity: Double,
        val support: Int,
        val isEnclosed: Boolean,
        val closest: Int,
    )

    private val files = files.sortedBy { it.number }

    fun align(): Map<T, Aligned> = files.mapNotNull { file -> align(file)?.let { file.file to it } }.toMap()

    private fun align(file: Numbered<T>): Aligned? {
        val around = files.filter { abs(it.number - file.number) <= WINDOW }
        val titled = around.filter { it.hasTitle }
        val scores = HashMap<Int, Double>()
        for (other in titled) {
            for ((position, similarity) in other.similarities) {
                if (similarity >= RELATED_WORDS) scores.merge(position - other.number, similarity, Double::plus)
            }
        }
        val best = scores.values.maxOrNull() ?: return null

        fun ownSimilarity(offset: Int) = file.similarities[file.number + offset] ?: 0.0
        // The distance can change close to the file, whose own title tells to which side it belongs then.
        val (offset, score) = scores
            .filter { it.value * 2 >= best }
            .maxWith(compareBy({ ownSimilarity(it.key) >= RELATED_WORDS }, { it.value }))
        val next = scores.filterKeys { it != offset }.values.maxOrNull() ?: 0.0
        val supporters = titled.filter { (it.similarities[it.number + offset] ?: 0.0) >= RELATED_WORDS }
        // Copies of a file are no further evidence.
        val support = supporters.map { it.number }.toSet().size
        val position = file.number + offset
        val own = ownSimilarity(offset)
        if (support < MIN_SUPPORT || support * 5 < titled.map { it.number }.toSet().size * 2) return null
        if (next * 2 > score && own < RELATED_WORDS) return null
        val isLikeOther = file.similarities.any { (other, similarity) ->
            other != position && similarity >= STRONG && similarity > own * 1.5
        }
        if (isLikeOther) return null
        return Aligned(
            position = position,
            similarity = own,
            support = support,
            isEnclosed = supporters.any { it.number < file.number } && supporters.any { it.number > file.number },
            closest = supporters.minBy { abs(it.number - file.number) }.number + offset,
        )
    }

    private companion object {
        const val WINDOW = 8
        const val MIN_SUPPORT = 3
        const val STRONG = 0.6
    }
}
