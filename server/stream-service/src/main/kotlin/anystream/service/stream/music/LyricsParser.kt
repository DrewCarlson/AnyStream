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
package anystream.service.stream.music

import anystream.models.Lyrics
import anystream.models.LyricsLine
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/** More is no text that somebody sings, and a file can't fill the memory with it. */
private const val MAX_LINES = 5_000
private const val MAX_LINE_LENGTH = 1_000

private const val TIME = """(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?"""
private val TIMESTAMP = Regex("""\[$TIME]""")
private val WORD_TIMESTAMP = Regex("<$TIME>")

private val INFORMATION = Regex("""\[(ar|al|ti|au|by|id|la|lr|re|ve|tool|length|offset|#)\s*:.*]""", RegexOption.IGNORE_CASE)

private val OFFSET = Regex("""\[offset\s*:\s*([+-]?\d{1,9})\s*]""", RegexOption.IGNORE_CASE)

/** Reads the LRC format and plain text. */
internal fun parseLyrics(text: String): Lyrics {
    val content = text
        .lineSequence()
        .take(MAX_LINES)
        .map { it.trim().take(MAX_LINE_LENGTH) }
        .toList()
    // A positive one lets the lines appear sooner.
    val offset = content.firstNotNullOfOrNull(OFFSET::matchEntire)?.run { groupValues[1].toInt().milliseconds } ?: ZERO
    val lines = content.filterNot(INFORMATION::matches)
    val timed = lines
        .asSequence()
        .flatMap { line -> parseTimedLine(line, offset) }
        .take(MAX_LINES)
        .sortedBy { it.start }
        .toList()
    // Editors that need a time for every line write the same one when they don't know it.
    if (timed.isNotEmpty() && (timed.size == 1 || timed.first().start != timed.last().start)) return Lyrics(timed)
    val words = if (timed.isEmpty()) lines else timed.map { it.text }
    return Lyrics(words.dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }.map { LyricsLine(it) })
}

/** One line for each of the times at its start, as a chorus is often written only once. */
private fun parseTimedLine(
    line: String,
    offset: Duration,
): List<LyricsLine> {
    val starts = mutableListOf<Duration>()
    var rest = line
    while (true) {
        val match = TIMESTAMP.matchAt(rest, 0) ?: break
        starts += match.startTime(offset)
        rest = rest.substring(match.range.last + 1).trimStart()
    }
    // Some enhanced lyrics give only the words a time. An explicit line time takes priority.
    if (starts.isEmpty()) {
        val firstWord = WORD_TIMESTAMP.matchAt(rest, 0) ?: return emptyList()
        starts += firstWord.startTime(offset)
    }
    val text = rest.replace(WORD_TIMESTAMP, "").trim()
    return starts.map { LyricsLine(text, it) }
}

private fun MatchResult.startTime(offset: Duration): Duration {
    val (minutes, seconds, fraction) = destructured
    val start = minutes.toInt().minutes + seconds.toInt().seconds + fraction.padEnd(3, '0').toInt().milliseconds
    return maxOf(start - offset, ZERO)
}
