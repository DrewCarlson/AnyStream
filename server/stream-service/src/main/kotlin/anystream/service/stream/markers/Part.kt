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
package anystream.service.stream.markers

import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val MIN_LENGTH = 15.seconds

/**
 * Unrelated audio differs in 16 of 32 bits on average, and in 11 where it is the most similar for [MIN_LENGTH].
 * The same music differs in up to 8 with other codecs, and in 9 or more below a conversation.
 */
private const val TOLERATED_ERRORS = 10
private const val UNRELATED_ERRORS = 16

/** What may be different within a part, like a few words that are spoken over the music. */
private val MAX_INTERRUPTION = 3.seconds

/** How exactly a part has to be the same in comparisons with several episodes. */
private val MAX_DEVIATION = 3.seconds

/** The part ends up to this much earlier when there is silence, but never later, as people could already speak. */
private val SILENCE_DISTANCE = 2.seconds

/** How many other episodes have to contain the same part. */
private const val REQUIRED_EPISODES = 2

/** Then one episode more or less doesn't matter, as the logo of a network can be in more of them than the intro. */
private const val MANY_EPISODES = 3

/** How exactly the search for candidates looks. Neighboring numbers describe almost the same moment. */
private const val COARSE_STEP = 4

/** Indices of a fingerprint. */
internal data class Part(
    val start: Int,
    val end: Int,
) {
    val length get() = end - start
}

private class CommonPart(
    val part: Part,
    /** How many others contain it, also as a piece of a longer one. */
    val episodes: Int,
)

private class Match(
    val part: Part,
    val score: Int,
)

/**
 * Find the part of [episode] that most of the [others] contain too, like the music of an intro, and the longest one of
 * those. What only some of them have right before or after it can be a longer intro, but also music in their story, so it
 * isn't included. One other episode is not enough, as any two can share a flashback.
 */
internal fun findCommonPart(
    episode: IntArray,
    others: List<IntArray>,
    maxLength: Duration,
): Part? {
    if (others.size < REQUIRED_EPISODES) return null
    val parts = others.map { findSharedParts(episode, it, maxLength) }
    val deviation = frameCount(MAX_DEVIATION)
    val common = parts
        .flatten()
        .map { candidate ->
            val similar = parts.mapNotNull { shared ->
                shared.find { it.start in candidate.start.around(deviation) && it.end in candidate.end.around(deviation) }
            }
            // The one in the middle, or the shorter one of two.
            val start = similar.map { it.start }.sorted()[similar.size / 2]
            val end = similar.map { it.end }.sorted()[(similar.size - 1) / 2]
            val episodes = parts.count { shared ->
                shared.any { it.start <= candidate.start + deviation && it.end >= candidate.end - deviation }
            }
            CommonPart(Part(start, end), episodes)
        }.filter { it.episodes >= REQUIRED_EPISODES }
    val most = common.maxOfOrNull { it.episodes } ?: return null
    val (start, end) = common
        .filter { it.episodes == most || (it.episodes == most - 1 && it.episodes >= MANY_EPISODES) }
        .map { it.part }
        .maxBy { it.length }
    val silence = (end downTo end - frameCount(SILENCE_DISTANCE)).find { episode.getOrNull(it) == SILENT_FRAME }
    return Part(start, silence ?: end)
}

private fun Int.around(deviation: Int) = this - deviation..this + deviation

/** The parts of [first] that sound the same somewhere in [second]. */
internal fun findSharedParts(
    first: IntArray,
    second: IntArray,
    maxLength: Duration,
): List<Part> {
    val minLength = frameCount(MIN_LENGTH)
    val offsets = minLength - first.size..second.size - minLength
    // Comparing everything exactly would take several times as long.
    val candidates = offsets.filter { offset ->
        var isCandidate = false
        findMatches(first, second, offset, COARSE_STEP, minLength * 2 / 3) { isCandidate = true }
        isCandidate
    }
    val matches = mutableListOf<Match>()
    candidates
        .flatMap { it - 1..it + 1 }
        .filter(offsets::contains)
        .distinct()
        .forEach { findMatches(first, second, it, step = 1, minLength, matches::add) }
    // The same music also matches a bit with itself some beats later.
    val best = mutableListOf<Part>()
    matches.sortedByDescending { it.score }.forEach { match ->
        if (best.none { it.start < match.part.end && match.part.start < it.end }) best += match.part
    }
    // Longer ones are the same recording in both.
    return best.filter { it.length <= frameCount(maxLength) }
}

/** Compare every [step]th number of [first] with what is [offset] later in [second]. */
private inline fun findMatches(
    first: IntArray,
    second: IntArray,
    offset: Int,
    step: Int,
    minLength: Int,
    onMatch: (Match) -> Unit,
) {
    val maxDrop = frameCount(MAX_INTERRUPTION) * (UNRELATED_ERRORS - TOLERATED_ERRORS) / step
    var score = 0
    var start = 0
    var bestScore = 0
    var bestEnd = 0
    val from = maxOf(0, -offset)
    val to = minOf(first.size, second.size - offset)
    for (i in from..<to + step step step) {
        val isEnd = i >= to
        if (!isEnd) {
            val a = first[i]
            val b = second[i + offset]
            val errors = if (a == SILENT_FRAME || b == SILENT_FRAME) UNRELATED_ERRORS else (a xor b).countOneBits()
            if (score == 0) start = i
            score += TOLERATED_ERRORS - errors
            if (score > bestScore) {
                bestScore = score
                bestEnd = i + 1
            }
        }
        if (isEnd || score <= 0 || score < bestScore - maxDrop) {
            if (bestEnd - start >= minLength) onMatch(Match(Part(start, bestEnd), bestScore))
            score = 0
            bestScore = 0
            bestEnd = 0
        }
    }
}
