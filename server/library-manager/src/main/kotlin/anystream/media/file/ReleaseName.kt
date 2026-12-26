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
import java.time.Year

/** The first films were made in the 1880s. */
private const val FIRST_YEAR = 1888

private val AND = Regex("""\band\b""")
private val BRACKETED_YEAR = Regex("""\s*[(\[](\d{4})[)\]]""")

/** The dots of initials, like in "S.W.A.T.2003", are part of the title. */
private val SEPARATOR = Regex("""((?<=\b\p{L})\.(?=\p{L}\b))|[._]""")
private val YEAR = Regex("""\d{4}""")

/** Tags like "{tmdb-438631}", "{edition-Final Cut}", "[tmdbid-438631]" and "[tt1160419]". */
private val TAG = Regex("""\s*(?:\{[^{}]*\}|\[(?:[a-z]+[-=](?:tt)?|tt)\d+])""", RegexOption.IGNORE_CASE)

/** Words that describe the file, and never appear in titles. */
internal val RELEASE_TAG = Regex(
    """(?:\d{3,4}[pi]|blu-?ray|b[dr]-?rip|bd-?remux|remux|web-?dl|web-?rip|hdtv|dvd-?rip|[xh]\.?26[45]|hevc|avc|uhd|hdr10\+?|s\d{1,2}(?:-?s?\d{1,2})?)(?:-.*)?""",
    RegexOption.IGNORE_CASE,
)

internal data class ReleaseName(
    val title: String,
    val year: Int?,
)

/** Reads names like `Title (2004)`, `Title (2004) 1080p` and `Title.2004.1080p.BluRay.x264-GROUP`. */
internal fun parseReleaseName(taggedName: String): ReleaseName {
    val name = withoutTags(taggedName)
    BRACKETED_YEAR
        .findAll(name)
        .lastOrNull { it.range.first > 0 && it.groupValues[1].toInt().isReleaseYear() }
        ?.let { return ReleaseName(name.take(it.range.first).unscene(), it.groupValues[1].toInt()) }

    val isScene = name.isScene()
    val words = name.unscene().split(' ').filter(String::isNotEmpty)
    val tag = words.indexOfFirst { word -> RELEASE_TAG.matches(word) }.takeIf { it > 0 }
    // Without other signs of a release name, the number is part of a title like "Wonder Woman 1984".
    if (!isScene && tag == null) return ReleaseName(name.trim(), null)
    val described = words.take(tag ?: words.size)
    val year = described.indexOfLast { YEAR.matches(it) && it.toInt().isReleaseYear() }.takeIf { it > 0 }
    return ReleaseName(
        title = described.take(year ?: described.size).joinToString(" ").trimEnd(' ', '-'),
        year = year?.let { described[it].toInt() },
    )
}

/** What describes the version in names like `Title (2004) - Final Cut` and `Title.2004.Final.Cut.1080p`, empty without a year. */
internal fun textBehindYear(taggedName: String): String {
    val name = withoutTags(taggedName)
    BRACKETED_YEAR
        .findAll(name)
        .lastOrNull { it.range.first > 0 && it.groupValues[1].toInt().isReleaseYear() }
        ?.let { return name.drop(it.range.last + 1) }
    val year = parseReleaseName(name).year?.toString() ?: return ""
    return name
        .unscene()
        .split(' ')
        .run { drop(lastIndexOf(year) + 1) }
        .joinToString(" ")
}

internal fun withoutTags(name: String): String = TAG.replace(name, "").ifBlank { name }

/** Without accents, "&" and "and", which file names often lack. */
internal fun String.normalizedTitle(): String {
    // Also turns "Alien³" into "Alien3".
    val title = Normalizer.normalize(lowercase(), Normalizer.Form.NFKD)
    return title.replace(AND, "").filter(Char::isLetterOrDigit).ifEmpty { title.filter(Char::isLetterOrDigit) }
}

internal fun Int.isReleaseYear(): Boolean = this in FIRST_YEAR..Year.now().value + 1

private fun String.isScene(): Boolean = ' ' !in trim() && any { it == '.' || it == '_' }

private fun String.unscene(): String {
    return if (isScene()) SEPARATOR.replace(this) { it.groupValues[1].ifEmpty { " " } }.trim() else trim()
}
