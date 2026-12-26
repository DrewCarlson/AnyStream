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
package anystream.books.mobi

import java.nio.charset.Charset
import java.util.TreeMap

private const val MAX_CHAPTERS = 4_000
private val IGNORE_CASE = RegexOption.IGNORE_CASE
private val PAGE_BREAK = Regex("<mbp:pagebreak\\b[^<>]*>", IGNORE_CASE)
private val LINK = Regex("(<a\\s[^<>]*?)\\bfilepos\\s*=\\s*[\"']?(\\d{1,10})[\"']?", IGNORE_CASE)
private val IMAGE = Regex("<img\\s[^<>]*>", IGNORE_CASE)
private val IMAGE_NUMBER = Regex("\\brecindex\\s*=\\s*[\"']?(\\d{1,5})", IGNORE_CASE)
private val OTHER_IMAGE_NUMBER = Regex("\\b(?:hi|low)recindex\\s*=\\s*[\"']?(\\d{1,5})", IGNORE_CASE)
private val CONTENTS_PAGE = Regex("<reference\\s[^<>]*\\btype\\s*=\\s*[\"']?toc\\b[^<>]*>", IGNORE_CASE)
private val POSITION = Regex("\\bfilepos\\s*=\\s*[\"']?(\\d{1,10})", IGNORE_CASE)
private val LINK_WITH_TEXT =
    Regex("<a\\s[^<>]*\\bfilepos\\s*=\\s*[\"']?(\\d{1,10})[^<>]*>(.{1,1000}?)</a>", setOf(IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
private val TAG = Regex("<[^<>]*>")

/** What can't be in the body of a chapter, or only means something to old readers. */
private val REMOVED = Regex("</?(?:html|head|body|guide|reference|mbp:\\w+)\\b[^<>]*>", IGNORE_CASE)
private val BLOCK = Regex("<(?:p|div|blockquote|li|h[1-6])\\s[^<>]*>", IGNORE_CASE)
private val HEIGHT = Regex("\\sheight\\s*=\\s*[\"']?(\\d+(?:\\.\\d+)?(?:em|pt|px|%)?)(?=[\"'\\s/>])", IGNORE_CASE)
private val WIDTH = Regex("\\swidth\\s*=\\s*[\"']?(-?\\d+(?:\\.\\d+)?(?:em|pt|px|%)?)(?=[\"'\\s/>])", IGNORE_CASE)
private val STYLE = Regex("\\sstyle\\s*=", IGNORE_CASE)
private val BODY = Regex("<body\\b", IGNORE_CASE)
private val PICTURE = Regex("<img\\b", IGNORE_CASE)

/** Without styles of its own, paragraphs are only told apart by their first line. */
private const val CHAPTER_START =
    "<html><head><meta charset=\"utf-8\"><title></title>" +
        "<style>p{margin:0;text-indent:1.5em}blockquote{margin:0 0 0 2em}img{max-width:100%}</style></head><body>"
private const val CHAPTER_END = "</body></html>"

/**
 * The older format: one HTML page without styles. Page breaks separate the chapters, and links refer to positions.
 *
 * @param nameOf the file of a picture by its number.
 */
internal fun readMobi6(
    records: PalmDatabase,
    header: MobiHeader,
    nameOf: (Int) -> String?,
): MobiBook {
    val charset = header.charset
    val markup = header.readText().toMarkup().let { if (header.hasMarkup || "<html" in it.take(1_000).lowercase()) it else toHtml(it) }
    val contents = readContents(records, header.record(244), charset) { it[1] }.ifEmpty { readContentsPage(markup, charset) }
    val chapters = findChapters(markup, contents)

    // Every place that something refers to, by the position that it is referred to with.
    val places = (LINK.findAll(markup).mapNotNull { it.groupValues[2].toIntOrNull() } + contents.map { it.position })
        .filter { it in 1..<markup.length }
        .distinct()
        .associateWith { markup.startOf(it) }

    fun chapterAt(place: Int): Int = chapters.binarySearch(place).let { if (it < 0) -it - 2 else it }.coerceAtLeast(0)

    fun anchorAt(place: Int): String? = "at$place".takeIf { chapters.binarySearch(place) < 0 }

    val anchors = TreeMap<Int, String>()
    places.values.forEach { place -> anchorAt(place)?.let { anchors[place] = "<a id=\"$it\"></a>" } }
    val pages = chapters.mapIndexed { index, start ->
        val end = chapters.getOrElse(index + 1) { markup.length }
        val text = markup
            .withInsertions(anchors.subMap(start, end), start..<end)
            .replace(LINK) { link ->
                val place = places[link.groupValues[2].toIntOrNull()] ?: 0
                "${link.groupValues[1]}href=\"${chapterName(chapterAt(place))}${anchorAt(place)?.let { "#$it" }.orEmpty()}\""
            }.replace(IMAGE) { image ->
                val number = (IMAGE_NUMBER.find(image.value) ?: OTHER_IMAGE_NUMBER.find(image.value))?.groupValues?.get(1)?.toInt()
                val name = number?.let(nameOf)
                if (name == null) "" else "<img src=\"$name\"${image.value.drop("<img".length)}"
            }.replace(BLOCK) { withStyle(it.value) }
            .replace(REMOVED, "")
        (CHAPTER_START + text + CHAPTER_END).toUtf8(charset)
    }
    val lines = contents.mapNotNull { target ->
        val place = places[target.position] ?: 0
        ContentsLine(target.title ?: return@mapNotNull null, chapterAt(place), anchorAt(place), target.level)
    }
    return MobiBook(pages, emptyMap(), lines)
}

/** Where the chapters start. Ones without anything to see belong to the next one. */
private fun findChapters(
    markup: String,
    contents: List<ContentsTarget>,
): List<Int> {
    val breaks = PAGE_BREAK.findAll(markup).map { it.range.first }.toList()
    // One long page is hard to use, but some files have nothing else.
    val starts = breaks.ifEmpty {
        contents.filter { it.level == 0 && it.position in 1..<markup.length }.map { markup.startOf(it.position) }
    }
    val chapters = mutableListOf(0)
    var from = BODY.find(markup)?.range?.first ?: 0
    var isEmpty = true
    for (start in starts.asSequence().filter { it > from }.plus(markup.length)) {
        isEmpty = isEmpty && !hasContent(markup.substring(from, start))
        from = start
        if (isEmpty || chapters.size == MAX_CHAPTERS) continue
        chapters += start
        isEmpty = true
    }
    // The end of the text, or a last chapter without anything.
    if (chapters.size > 1) chapters.removeLast()
    return chapters
}

private fun hasContent(markup: String): Boolean =
    PICTURE.containsMatchIn(markup) || markup.replace(TAG, "").replace("&nbsp;", "").any { it > ' ' && it != '\u00A0' }

/** Old files have no index, but often a page with links that the guide leads to. */
private fun readContentsPage(
    markup: String,
    charset: Charset,
): List<ContentsTarget> {
    val position = CONTENTS_PAGE
        .find(markup)
        ?.let { POSITION.find(it.value) }
        ?.groupValues
        ?.get(1)
        ?.toIntOrNull() ?: return emptyList()
    if (position !in markup.indices) return emptyList()
    val start = markup.startOf(position)
    // The page can start with a break itself.
    val end = PAGE_BREAK.find(markup, minOf(markup.length, start + 100))?.range?.first ?: markup.length
    return LINK_WITH_TEXT
        .findAll(markup.substring(start, maxOf(start, end)))
        .map { link ->
            val text = String(link.groupValues[2].replace(TAG, " ").toByteArray(Charsets.ISO_8859_1), charset)
            ContentsTarget(toTitle(text), link.groupValues[1].toIntOrNull() ?: 0, level = 0)
        }.filter { it.title != null && it.position in 1..<markup.length }
        .toList()
}

/** The size of a paragraph means the space above it and before its first line here. */
private fun withStyle(tag: String): String {
    if (STYLE.containsMatchIn(tag)) return tag
    val styles = listOfNotNull(
        HEIGHT.find(tag)?.let { "margin-top:${withUnit(it.groupValues[1])}" },
        WIDTH.find(tag)?.let { "text-indent:${withUnit(it.groupValues[1])}" },
    )
    val name = tag.takeWhile { !it.isWhitespace() }
    return if (styles.isEmpty()) tag else "$name style=\"${styles.joinToString(";")}\"${tag.drop(name.length)}"
}

private fun withUnit(size: String) = if (size.last().isDigit()) "${size}px" else size

/** Of a text without any markup, with a paragraph for each line. */
private fun toHtml(text: String): String =
    text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .lineSequence()
        .joinToString("") { "<p>$it</p>" }
