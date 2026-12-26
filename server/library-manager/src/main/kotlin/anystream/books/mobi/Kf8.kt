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

import java.util.TreeMap

private const val MAX_FILES = 10_000

/** Far more than any book needs to put its chapters together. */
private const val MAX_MOVED_BYTES = 2_000_000_000L

private val IGNORE_CASE = RegexOption.IGNORE_CASE
private val POSITION = Regex("kindle:pos:fid:([0-9A-V]{4}):off:([0-9A-V]{10})", IGNORE_CASE)
private val FILE = Regex("kindle:(embed|flow):([0-9A-V]{4})(?:\\?mime=[\\w/.+-]*)?", IGNORE_CASE)
private val DRAWING = Regex("<img\\s[^<>]*kindle:flow:([0-9A-V]{4})\\?mime=image/svg\\+xml[^<>]*>", IGNORE_CASE)
private val BODY = Regex("<body\\b[^<>]*>", IGNORE_CASE)
private val ID = Regex("\\sid\\s*=\\s*[\"']([\\w.:-]+)[\"']", IGNORE_CASE)
private val ANY_ID = Regex("\\sid\\s*=", IGNORE_CASE)

/** A piece of a chapter, which is put into it at [position] of the finished text. */
private class Fragment(
    val position: Int,
    val length: Int,
)

/** A chapter that starts at [start] of the finished text of all chapters. */
private class Part(
    val start: Int,
    val markup: String,
) {
    /** Links can't lead to anything before it. */
    val bodyStart = BODY.find(markup)?.run { range.last + 1 } ?: 0

    /** What was added so that links lead there. */
    val additions = TreeMap<Int, String>()
    private val ids = HashMap<Int, String>()

    /** The id of the element at [position], which gets one when it has none. Null for the start of the chapter. */
    fun idAt(position: Int): String? {
        val place = markup.startOf(position)
        if (place <= bodyStart) return null
        return ids.getOrPut(place) {
            val tag = markup.tagAt(place)
            tag?.let(ID::find)?.let { return@getOrPut it.groupValues[1] }
            val id = "at$place"
            if (tag == null || ANY_ID.containsMatchIn(tag)) {
                additions[place] = "<a id=\"$id\"></a>"
            } else {
                additions[place + tag.indexOfFirst { it.isWhitespace() || it == '/' || it == '>' }] = " id=\"$id\""
            }
            id
        }
    }
}

/**
 * The newer format, which is made of the XHTML and CSS files of an EPUB. The chapters are cut into pieces: a skeleton for
 * each one, and the fragments that are put into it.
 *
 * @param nameOf the file of a picture or font by its number.
 */
internal fun readKf8(
    records: PalmDatabase,
    header: MobiHeader,
    nameOf: (Int) -> String?,
): MobiBook {
    val flows = splitFlows(records, header)
    val fragments = header.record(248)?.let { readFragments(records, it) }.orEmpty()
    val parts = buildParts(flows.first(), header.record(252)?.let { MobiIndex.read(records, it).entries }.orEmpty(), fragments)

    fun positionOf(
        fragment: Int,
        offset: Int,
    ): Int? = fragments.getOrNull(fragment)?.let { (it.position.toLong() + offset).coerceIn(0, Int.MAX_VALUE.toLong()).toInt() }

    fun findPart(position: Int): Int = parts.binarySearchBy(position) { it.start }.let { if (it < 0) -it - 2 else it }.coerceAtLeast(0)

    fun anchorAt(position: Int): String? {
        val part = parts[findPart(position)]
        return if (position - part.start in part.markup.indices) part.idAt(position - part.start) else null
    }

    val contents = readContents(records, header.record(244), header.charset) { entry -> entry[6]?.let { positionOf(it, entry[6, 1] ?: 0) } }
        .mapNotNull { ContentsLine(it.title ?: return@mapNotNull null, findPart(it.position), anchorAt(it.position), it.level) }
    val links = HashMap<String, String>()
    for (part in parts) {
        for (link in POSITION.findAll(part.markup)) {
            if (link.value in links) continue
            val (fragment, offset) = link.destructured
            val position = positionOf(fragment.toInt(32), offset.toLong(32).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) ?: 0
            links[link.value] = chapterName(findPart(position)) + anchorAt(position)?.let { "#$it" }.orEmpty()
        }
    }

    val names = flows.map { if ("<svg" in it.take(1_000)) "svg" else "css" }.mapIndexed { index, type -> "flow$index.$type" }

    fun String.withFileNames() =
        FILE.replace(this) { match ->
            val number = match.groupValues[2].toInt(32)
            val name = if (match.groupValues[1].equals("flow", ignoreCase = true)) names.getOrNull(number) else nameOf(number)
            name ?: "missing"
        }

    // Drawings are part of the page, a picture in a file of its own couldn't show others.
    var drawingBytes = 0L
    val chapters = parts.map { part ->
        part.markup
            .withInsertions(part.additions)
            .replace(DRAWING) { image ->
                val drawing = flows.getOrNull(image.groupValues[1].toInt(32)).orEmpty()
                drawingBytes += drawing.length
                if (drawingBytes > MAX_TEXT_BYTES) throw damagedBook()
                drawing.substring(drawing.indexOf("<svg").coerceAtLeast(0))
            }.replace(POSITION) { links[it.value].orEmpty() }
            .withFileNames()
            .toUtf8(header.charset)
    }
    val files = names
        .zip(flows)
        .drop(1)
        .associate { (name, flow) -> name to flow.withFileNames().toUtf8(header.charset) }
    return MobiBook(chapters, files, contents)
}

/** The first one has the text of all chapters, the others are styles and drawings. */
private fun splitFlows(
    records: PalmDatabase,
    header: MobiHeader,
): List<String> {
    val text = header.readText()
    val table = header.record(192)?.takeIf { header.field(196) > 1 }?.let { records.read(it) } ?: return listOf(text.toMarkup())
    if (table.text(0, 4) != "FDST") throw damagedBook()
    val count = table.u32(8)
    if (count !in 1..MAX_FILES) throw damagedBook()
    var last = 0
    return List(count) { index ->
        val start = table.u32(12 + index * 8)
        val end = table.u32(16 + index * 8).coerceAtMost(text.size)
        if (start < last || end < start) throw damagedBook()
        last = end
        String(text, start, end - start, Charsets.ISO_8859_1)
    }
}

private fun readFragments(
    records: PalmDatabase,
    record: Int,
): List<Fragment> =
    MobiIndex.read(records, record).entries.map { entry ->
        Fragment(entry.name.trim().toIntOrNull() ?: throw damagedBook(), entry[6, 1] ?: throw damagedBook())
    }

/** After each skeleton come its fragments in the [text]. */
private fun buildParts(
    text: String,
    skeletons: List<IndexEntry>,
    fragments: List<Fragment>,
): List<Part> {
    if (skeletons.isEmpty()) return listOf(Part(0, text))
    if (skeletons.size > MAX_FILES) throw damagedBook()
    var nextFragment = 0
    var at = 0
    var moved = 0L

    fun take(length: Int): Int {
        if (length !in 0..text.length - at) throw damagedBook()
        return at.also { at += length }
    }
    return skeletons.map { skeleton ->
        val start = skeleton[6] ?: throw damagedBook()
        if (start < at) throw damagedBook()
        at = start
        val from = take(skeleton[6, 1] ?: throw damagedBook())
        val markup = StringBuilder().append(text, from, at)
        repeat(skeleton[1] ?: 0) {
            val fragment = fragments.getOrNull(nextFragment++) ?: throw damagedBook()
            val position = fragment.position - start
            if (position !in 0..markup.length) throw damagedBook()
            moved += markup.length - position + fragment.length
            if (moved > MAX_MOVED_BYTES) throw damagedBook()
            val fragmentStart = take(fragment.length)
            markup.insert(outsideOfTag(markup, position), text, fragmentStart, at)
        }
        Part(start, markup.toString())
    }
}

/** Some files put a fragment in the middle of the tag that it belongs behind. */
private fun outsideOfTag(
    markup: CharSequence,
    position: Int,
): Int {
    val start = markup.startOf(position)
    return if (start == position) position else markup.tagAt(start)?.let { start + it.length } ?: position
}
