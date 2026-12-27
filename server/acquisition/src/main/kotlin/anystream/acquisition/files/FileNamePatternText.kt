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
package anystream.acquisition.files

import anystream.models.ColonStyle
import java.text.Normalizer

/** Not allowed by Windows, and so not by many SMB servers either. Slashes separate folders. */
internal const val FORBIDDEN_CHARACTERS = ":*?\"<>|"

private const val ELLIPSIS = "..."
private val SPACES = Regex("""\s+""")
private val EMPTY_DASHES = Regex(""" -(?: +-)+(?= )""")

/** Windows opens a device for these, also with an extension behind them. */
private val DEVICE_NAME = Regex("""(?:con|prn|aux|nul|(?:com|lpt)[0-9¹²³])(?=\.|$)""", RegexOption.IGNORE_CASE)

private val YEAR_AT_END = Regex("""\s*\((\d{4})\)$""")
private val ARTICLE = Regex("""^(the|an|a)\s+(.+?)((?:\s*\([^()]*\))*)$""", RegexOption.IGNORE_CASE)

/** Removed from clean titles wherever they are. */
private val ALWAYS_REMOVED = Regex("""["`()\[\]{}/\\]""")

/** The one of "Don't" stays, those of "Movie's" and "Movie: Part" don't. */
private val REMOVED_AT_WORD_END = Regex("""'(?=[sm](?:\s|$))|[':?,](?=\s|$)""", RegexOption.IGNORE_CASE)
private val SINGLE_PUNCTUATION = Regex("""(?<=^|\s)[,<>;:'|~!?@$%^*\-_=]+(?=\s|$)""")

/** Removes what isn't allowed in the name of a file from a value, which can't add a folder either. */
internal fun String.toFileNameText(colonStyle: ColonStyle): String =
    replaceColons(colonStyle)
        .map { char ->
            when {
                char == '/' || char == '\\' || char == '*' -> "-"
                char == '|' -> " - "
                char == '"' -> "'"
                char == '?' || char == '<' || char == '>' -> ""
                char.isWhitespace() -> " "
                char.isISOControl() -> ""
                else -> char.toString()
            }
        }.joinToString("")
        .replace(SPACES, " ")
        .trim()

private fun String.replaceColons(style: ColonStyle): String =
    when (style) {
        ColonStyle.DELETE -> replace(":", "")
        ColonStyle.DASH -> replace(":", "-")
        ColonStyle.SPACE_DASH -> replace(":", " -")
        ColonStyle.SPACE_DASH_SPACE -> replace(":", " - ")
        ColonStyle.SMART -> replace(": ", " - ").replace(":", "-")
    }

/** Repairs what missing values leave behind, and what Windows doesn't allow for a complete name. */
internal fun String.toFileName(): String {
    val name = Normalizer
        .normalize(this, Normalizer.Form.NFC)
        .replace(SPACES, " ")
        .replace(EMPTY_DASHES, " -")
        // Dots at the start hide a file, and those at the end are lost on Windows.
        .trim(' ', '-', '_', '.')
    val device = DEVICE_NAME.matchAt(name, 0) ?: return name
    return device.value + "_" + name.drop(device.value.length)
}

internal val String.byteCount: Int get() = toByteArray().size

/** At most [maximum] bytes in UTF-8, without cutting a character into pieces. */
internal fun String.takeBytes(maximum: Int): String {
    var bytes = 0
    var end = 0
    while (end < length) {
        val size = Character.charCount(codePointAt(end))
        bytes += substring(end, end + size).byteCount
        if (bytes > maximum) break
        end += size
    }
    return take(end)
}

/** Shortened to [maximum] bytes including the dots, at its end or its start. */
internal fun String.shorten(
    maximum: Int,
    isAtStart: Boolean = false,
): String {
    if (byteCount <= maximum) return this
    val textBytes = maximum - ELLIPSIS.length
    if (textBytes <= 0) return if (isAtStart) takeLastBytes(maximum) else takeBytes(maximum)
    return if (isAtStart) {
        ELLIPSIS + takeLastBytes(textBytes).trimStart()
    } else {
        takeBytes(textBytes).trimEnd(' ', '.', ',', '-') + ELLIPSIS
    }
}

private fun String.takeLastBytes(maximum: Int): String {
    var bytes = 0
    var start = length
    while (start > 0) {
        val size = Character.charCount(codePointBefore(start))
        bytes += substring(start - size, start).byteCount
        if (bytes > maximum) break
        start -= size
    }
    return drop(start)
}

/** Without most punctuation, like `Movies Title` for `Movie's Title`. */
internal fun String.cleanTitle(): String =
    replace("&", "and")
        .replace(ALWAYS_REMOVED, "")
        .replace(REMOVED_AT_WORD_END, "")
        .replace(SINGLE_PUNCTUATION, "")
        .replace(SPACES, " ")
        .trim()

/** `Matrix, The` for `The Matrix`. */
internal fun String.withArticleAtEnd(): String =
    ARTICLE.matchEntire(this)?.destructured?.let { (article, title, brackets) -> "$title, $article$brackets" } ?: this

internal fun String.withoutYear(): String = replace(YEAR_AT_END, "").ifEmpty { this }

/** Titles of some shows have their year already. */
internal fun String.withYear(year: Int?): String = if (year == null || YEAR_AT_END.containsMatchIn(this)) this else "$this ($year)"

/** For folders by letter. Everything but letters and digits is in one folder. */
internal fun String.firstCharacter(): String {
    val title = Normalizer.normalize(withArticleAtEnd(), Normalizer.Form.NFD)
    val first = title.firstOrNull { it.isLetterOrDigit() } ?: return "#"
    return first.uppercase()
}
