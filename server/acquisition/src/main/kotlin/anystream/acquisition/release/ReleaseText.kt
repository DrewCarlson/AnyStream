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

private const val DOMAIN =
    """(?:com|net|org|to|re|cc|me|info|tv|io|xyz|lol|fun|live|ws|pw|biz|se|nl|it|ru|eu|in|cx|top|win|site|club|link|space|day)"""

private val VIDEO_EXTENSION = anyCase("""\.(?:mkv|mp4|avi|m4v|mov|wmv|m2ts|mts|mpe?g|webm|flv|vob|ogm|divx|iso|img)$""")

/** In capital letters it's the short form of telesync. */
private val TS_EXTENSION = exactCase("""\.ts$""")
private val DISC_EXTENSION = anyCase("""\.(?:iso|img)$""")
private val POST_EXTENSION = anyCase(
    """(?:\.(?:part\d{1,3}\.rar|vol\d+\+\d+\.par2|par2|rar|r\d\d|7z(?:\.\d{3})?|zip|nzb|nfo|sfv|srr|\d{3}))$""",
)

private val QUOTED = Regex(""""([^"]+)"""")
private val POST_MARKER = anyCase("""yenc|[\[(]\d+(?:/| of )\d+[\])]""")
private val PART_COUNTER = anyCase(
    """^\s*(?:[\[(]\s*\d+\s*(?:/|of)\s*\d+\s*[\])]\s*[-:]?\s*)+|""" +
        """\s*(?:yenc)?\s*[\[(]\s*\d+\s*(?:/|of)\s*\d+\s*[\])]\s*$|\s+yenc\s*$""",
)

/** Newsreaders add the password of an NZB to its name. */
private val PASSWORD = Regex("""\{\{.*?\}\}\s*$""")
private val REPOST_SUFFIX = anyCase(
    """(?:[-. _]+|\[)(?:xpost|x-post|obfuscated|obfuscation|scrambled|asrequested|postbot|buymore|nzbgeek|chamele0n|""" +
        """whiterev|wrteam|cp|rakuv(?:finhel)?|alternativetorelease|repost|sample|proof|4p|4planet)\]?$""",
)
private val SITE_IN_FRONT = anyCase(
    """^\s*(?:[\[({]\s*(?:www\.)?[\w-]+(?:\.[\w-]+)*\.$DOMAIN\s*[\])}]|""" +
        """www[. ][\w-]+(?:[. ][\w-]+)*?[. ]$DOMAIN(?=\s*-|\s))[\s._-]*(?=\S)""",
)
private val SITE_AT_THE_END = anyCase(
    """[\s._-]*(?:[\[({]\s*(?:(?:www\.)?[\w-]+(?:\.[\w-]+)*\.$DOMAIN|eztv|rarbg|tgx|rartv|ettv|glodls|1337x|public|req)""" +
        """\s*[\])}]|[\s-]+www\.[\w-]+\.$DOMAIN)\s*$""",
)

/** Groups with separators in their name, or that stand without a dash. */
internal val KNOWN_GROUP = anyCase(
    """(?:[-. ]|(?<=\())(D-Z0N3|E\.N\.D|KRaLiMaRKo|YTS\.(?:MX|AM|AG|LT)|Tigole|QxR|Eml HDTeam|afm72|FraMeSToR)[\])]*$""",
)

/** Some posters write names backwards. */
private val REVERSED = anyCase("""(?<!<L>)(?:p0801|p0612|p027|[45]62[xh]|\d\de\d\ds)(?!<L>)""")
private val NOT_REVERSED = anyCase("""<A>(?:\d{3,4}p|s\d\de\d\d)<Z>""")

private val LONG_SEPARATOR = Regex("""[\s._-]{4,}""")
private val HEXADECIMAL = Regex("""[0-9a-fA-F-]{16,}""")
private val SEPARATOR = Regex("""[ ._]""")
private val NUMBERED_EPISODE = Regex("""[sS]\d+[eE]\d+""")
private val CHANGE_OF_CASE = Regex("""[a-z][A-Z]""")
private val LONG_HEXADECIMAL = exactCase("""<A>(?=[A-Za-z]*\d)(?=\d*[A-Za-z])[0-9A-Fa-f]{12,}<Z>""")
private val LONG_MIXED = Regex("""(?=.*\d)(?=.*[A-Za-z])[A-Za-z0-9]{16,}""")

internal class CleanName(
    val text: String,
    /** Whether the name is the one of a disc image. */
    val isDiscImage: Boolean,
)

/** Removes everything around the real name that came from posting, uploading or saving it. */
internal fun cleanName(name: String): CleanName {
    var text = withoutPostCounters(withCommonCharacters(name).trim())
    text = text.trim().replace(PASSWORD, "").trim(' ', '"')
    if (REVERSED.containsMatchIn(text) && !NOT_REVERSED.containsMatchIn(text)) text = text.reversed()

    var isDiscImage = false
    text = text.untilUnchanged { current ->
        val posted = current.replace(POST_EXTENSION, "")
        if (DISC_EXTENSION.containsMatchIn(posted)) isDiscImage = true
        posted.replace(VIDEO_EXTENSION, "").replace(TS_EXTENSION, "")
    }
    text = text.untilUnchanged { current ->
        val original = current.replace(REPOST_SUFFIX, "").trimEnd()
        if (KNOWN_GROUP.containsMatchIn(original)) original else original.replace(SITE_AT_THE_END, "")
    }
    return CleanName(text.replace(SITE_IN_FRONT, "").trim(), isDiscImage)
}

private fun withCommonCharacters(name: String): String {
    val hasWideCharacters = name.any { it in '\uFF00'..'\uFFEF' }
    return (if (hasWideCharacters) Normalizer.normalize(name, Normalizer.Form.NFKC) else name)
        .withCommonDigits()
        .replace(LONG_SEPARATOR) { separator ->
            // Lines of dashes would take the patterns long to read.
            if (' ' in separator.value) (if ('-' in separator.value) " - " else " ") else separator.value.take(3)
        }.replace('【', '[')
        .replace('】', ']')
        .replace('「', '[')
        .replace('」', ']')
        .replace("&amp;", "&")
        .replace('’', '\'')
        .replace('–', '-')
}

/** Other alphabets and fonts have digits of their own, which patterns find as well. */
private fun String.withCommonDigits(): String {
    if (all { it.code < 128 }) return this
    return buildString(length) {
        this@withCommonDigits.codePoints().forEach { char ->
            if (Character.isDigit(char)) append(Character.digit(char, 10)) else appendCodePoint(char)
        }
    }
}

/** The name in subjects like `[01/50] - "Name.part01.rar" yEnc (1/200)`. */
private fun withoutPostCounters(subject: String): String {
    val quoted = QUOTED.find(subject)?.groupValues?.get(1)
    if (quoted != null && ('.' in quoted || POST_MARKER.containsMatchIn(subject))) return quoted
    return subject.untilUnchanged { it.replace(PART_COUNTER, "") }
}

/** Never makes a text empty. */
private inline fun String.untilUnchanged(change: (String) -> String): String {
    var current = this
    while (true) {
        val next = change(current)
        if (next == current || next.isEmpty()) return current
        current = next
    }
}

/** Names that were made up by a program say nothing about the content. */
internal fun isObfuscated(name: String): Boolean {
    if (name.length < 2 || HEXADECIMAL.matches(name) || name.all(Char::isDigit)) return true
    if (SEPARATOR.containsMatchIn(name)) return false
    if (name.length <= 3) return true
    val isMixed = name.any(Char::isDigit) && name.any { it in 'a'..'z' || it in 'A'..'Z' }
    if (isMixed && !name.startsWith('[') && !DESCRIPTION.containsMatchIn(name) && !NUMBERED_EPISODE.containsMatchIn(name)) return true
    if ('-' in name) return false
    return (name.length >= 16 && CHANGE_OF_CASE.findAll(name).count() >= 4) ||
        (name.length >= 24 && name.all { it.code < 128 })
}

internal fun isObfuscatedTitle(title: String): Boolean = LONG_HEXADECIMAL.containsMatchIn(title) || LONG_MIXED.matches(title)

/** Replaces dots and underscores by spaces, except in numbers like 5.1. Everything keeps its position. */
internal fun spacedText(name: String): String {
    val hasSpaces = ' ' in name
    return buildString(name.length) {
        for ((index, char) in name.withIndex()) {
            val isSeparator = char == '_' || (char == '.' && !name.isDecimal(index, hasSpaces))
            append(if (isSeparator) ' ' else char)
        }
    }
}

private fun String.isDecimal(
    dot: Int,
    hasSpaces: Boolean,
): Boolean {
    fun isDigit(index: Int) = getOrNull(index)?.isDigit() == true
    if (!isDigit(dot - 1) || !isDigit(dot + 1) || isDigit(dot + 2)) return false
    // "11.5" is an episode between two others.
    if (isDigit(dot - 2) && !(hasSpaces && this[dot + 1] == '5')) return false
    // "Title.9.5x11" has a season, and "DDP5.1x264" a codec.
    return getOrNull(dot + 2)?.lowercaseChar() != 'x' || startsWith("26", dot + 3)
}

/** Replaces a part by spaces, so that everything else keeps its position. */
internal fun String.blank(
    start: Int,
    end: Int,
): String = replaceRange(start, end, " ".repeat(end - start))

private val INITIAL = exactCase("""((?<!<L>)\p{L})\.(?=\p{L}(?!<L>))""")
private val LAST_INITIAL = Regex("""\u0000(\p{L})\.""")
private val DOTS = Regex("""[._]""")
private val SPACES = Regex("""\s+""")
private val ENDS_WITH_INITIALS = Regex("""(?U)\w\.\w\.$""")
private val ENDS_WITH_INITIAL = Regex("""(?U)(?:^|[ .])\w\.$""")
private const val AROUND_TITLE = " -,:;+~|/[({"

/** The dots of initials, like in "S.W.A.T.2003", are part of the title. */
internal fun readableText(
    text: String,
    hasDots: Boolean,
): String {
    val spaced = if (hasDots) {
        text
            .replace(INITIAL, "$1\u0000")
            .replace(LAST_INITIAL, "\u0000$1\u0000")
            .replace(DOTS, " ")
            .replace('\u0000', '.')
    } else {
        text.replace('_', ' ')
    }
    val readable = spaced.replace(SPACES, " ")
    val isWithDot = ENDS_WITH_INITIALS.containsMatchIn(readable.trim())
    return readable.trim { it in AROUND_TITLE || (it == '.' && !isWithDot) }
}

private val BRACKETS = Regex("""^(.*?\S)\s*[\[(]\s*([^\])]+?)\s*[\])]\s*(.*)$""")
private val ALSO_KNOWN_AS = anyCase("""\s+(?:aka\s|a\.k\.a\.?|a k a\s)\s*""")
private val ALSO_KNOWN_AS_START = anyCase("""^(?:aka|a\.k\.a\.?)\s+""")
private val TITLE_SEPARATOR = Regex("""\S\s*[/|]\s+\S|\S\s+[/|]\s*\S""")
private val SLASH = Regex("""\s*[/|]\s*""")

/** Certainly between two titles, so that another one can be part of them. */
private val SPACED_SLASH = Regex("""\s+[/|]\s+""")
private val BRACKET = Regex("""[\[\]()]""")
private val OUTER_BRACKET = Regex("""^[(\[]|[)\]]$""")
private val LAST_BRACKETS = Regex("""[)\]]+$""")

/** Two letters in brackets that tell shows with the same title apart. */
internal val TITLE_COUNTRIES = setOf("US", "UK", "AU", "NZ", "CA", "IE")

/** All titles that [text] can mean, the most likely one first. */
internal fun findTitles(
    text: String,
    hasDots: Boolean,
): List<String> {
    val title = readableText(text, hasDots)
    val titles = LinkedHashSet<String>()

    fun add(candidate: String) {
        var clean = candidate.replace(SPACES, " ").trim { it in " -,:;+~|/" }
        if (clean.endsWith('.') && !ENDS_WITH_INITIAL.containsMatchIn(clean)) clean = clean.trimEnd('.')
        if (clean.any(Char::isLetterOrDigit)) titles += clean
    }

    val names = title.split(ALSO_KNOWN_AS)
    val brackets = BRACKETS.find(title)
    when {
        names.size > 1 && names.all(String::isNotEmpty) -> {
            names.forEach { add(it.trim().replace(OUTER_BRACKET, "")) }
            add(title)
        }

        TITLE_SEPARATOR.containsMatchIn(title) -> {
            title
                .split(SPACED_SLASH)
                .flatMap { if (TITLE_SEPARATOR.containsMatchIn(it)) it.split(SLASH) else listOf(it) }
                .forEach(::add)
        }

        brackets != null -> {
            val (before, bracketed, behind) = brackets.destructured
            val inner = bracketed.replace(ALSO_KNOWN_AS_START, "")
            if (inner !in TITLE_COUNTRIES) {
                add("$before $behind".trim())
                if (inner.length > 3) add(inner)
            }
            add(title.replace(BRACKET, ""))
        }

        else -> {
            add(title.replace(LAST_BRACKETS, ""))
        }
    }
    return titles.toList()
}
