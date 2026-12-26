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
package anystream.media.file

private val BRACKETED = Regex("""\{[^{}]*\}|\[[^\[\]]*]""")
private val DOTS = Regex("""[._]""")
private val SPACES = Regex("""\s+""")
private const val EDGES = " -._("

/** The title behind the episode in names like "Show - S01E02 - Title [1080p]" and "Show.S01E02.Title.1080p.WEB", null without one. */
internal fun TvFileNameParser.episodeTitle(name: String): String? {
    val text = textBehindFileEpisode(name)?.replace(BRACKETED, " ") ?: return null
    val words = (if (' ' in name.trim()) text else text.replace(DOTS, " ")).trim().split(SPACES)
    return words
        .takeWhile { word -> !RELEASE_TAG.matches(word.trim('(', ')')) }
        .joinToString(" ")
        .trim { it in EDGES }
        .ifEmpty { null }
}
