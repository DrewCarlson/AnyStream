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

import anystream.books.BookException
import java.nio.file.Path
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.io.path.outputStream

/** Has to be raised when the converted books change, so that they are made again. */
internal const val CONVERTER_VERSION = 1

private const val AUTHOR = 100
private const val PUBLISHER = 101
private const val DESCRIPTION = 103
private const val ISBN = 104
private const val SUBJECT = 105
private const val DATE = 106
private const val NEWER_FORMAT = 121
private const val COVER = 201
private const val THUMBNAIL = 202
private const val LANGUAGE = 524
private const val DIRECTION = 527

private const val MARKUP_TYPE = "application/xhtml+xml"

private val TYPES = mapOf(
    "css" to "text/css",
    "svg" to "image/svg+xml",
    "jpg" to "image/jpeg",
    "png" to "image/png",
    "gif" to "image/gif",
    "webp" to "image/webp",
    "ttf" to "font/ttf",
)

/**
 * Writes the book in [file] to [target] as an EPUB.
 *
 * @param isComplete false for only the text and cover, when nobody is going to read it.
 */
internal fun convertMobi(
    file: Path,
    target: Path,
    isComplete: Boolean = true,
) = try {
    PalmDatabase.open(file).use { convert(it, target, isComplete) }
} catch (_: IndexOutOfBoundsException) {
    // Something refers to a place outside of its record.
    throw damagedBook()
}

private fun convert(
    records: PalmDatabase,
    target: Path,
    isComplete: Boolean,
) {
    val old = MobiHeader(records, start = 0)
    // Many files have the book in both formats. The number is the one after the record that separates them.
    val new = old
        .number(NEWER_FORMAT)
        ?.takeIf { !old.isKf8 && it in 1 until records.size && records.readStart(it - 1, 8).text(0, 8) == "BOUNDARY" }
        ?.let { MobiHeader(records, it) }
    val header = new ?: old
    if (old.isProtected || header.isProtected) throw BookException("This book is copy-protected and can't be opened")

    // Pictures are only in the file once, and counted from the first one of the older format.
    val ranges = listOfNotNull(
        old.record(108)?.let { it until (new?.start ?: records.size) },
        new?.record(108)?.let { it until records.size },
    )
    val resources = MobiResources(records, ranges)
    val book = if (header.isKf8) readKf8(records, header, resources::nameOf) else readMobi6(records, header, resources::nameOf)
    val cover = (header.number(COVER) ?: header.number(THUMBNAIL))?.let { resources.nameOf(it + 1) }
    val files = if (isComplete) resources.all else listOfNotNull(cover)

    ZipOutputStream(target.outputStream().buffered()).use { zip ->
        // Pictures are packed already.
        zip.setLevel(Deflater.BEST_SPEED)

        fun add(
            name: String,
            bytes: ByteArray,
        ) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(bytes)
            zip.closeEntry()
        }
        add("mimetype", "application/epub+zip".encodeToByteArray())
        add("META-INF/container.xml", CONTAINER.encodeToByteArray())
        add("content.opf", createPackage(header, book, files, cover).encodeToByteArray())
        add("toc.ncx", createContents(book.contents).encodeToByteArray())
        book.chapters.forEachIndexed { index, chapter -> add(chapterName(index), chapter) }
        book.files.forEach { (name, bytes) -> add(name, bytes) }
        for (name in files) resources.read(name)?.let { add(name, it) }
    }
}

private const val CONTAINER =
    "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\"><rootfiles>" +
        "<rootfile full-path=\"content.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>"

private fun createPackage(
    header: MobiHeader,
    book: MobiBook,
    files: List<String>,
    cover: String?,
): String =
    buildString {
        append("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"2.0\">")
        append("<metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\">")

        fun add(
            name: String,
            values: List<String>,
        ) = values.forEach { append("<dc:$name>").append(escape(it)).append("</dc:$name>") }
        add("title", listOfNotNull(header.title))
        add(
            "creator",
            header
                .texts(AUTHOR)
                .flatMap { it.split(';') }
                .map(String::trim)
                .filter(String::isNotEmpty),
        )
        add("publisher", header.texts(PUBLISHER))
        add("description", header.texts(DESCRIPTION).take(1))
        add("identifier", header.texts(ISBN))
        add(
            "subject",
            header
                .texts(SUBJECT)
                .flatMap { it.split(';') }
                .map(String::trim)
                .filter(String::isNotEmpty),
        )
        add("date", header.texts(DATE).take(1))
        add("language", header.texts(LANGUAGE).take(1))
        if (cover != null) append("<meta name=\"cover\" content=\"$cover\"/>")
        append("</metadata><manifest><item id=\"ncx\" href=\"toc.ncx\" media-type=\"application/x-dtbncx+xml\"/>")
        val chapters = book.chapters.indices.map(::chapterName)
        chapters.forEach { append("<item id=\"$it\" href=\"$it\" media-type=\"$MARKUP_TYPE\"/>") }
        (book.files.keys + files).forEach { append("<item id=\"$it\" href=\"$it\" media-type=\"${TYPES[it.substringAfterLast('.')]}\"/>") }
        append("</manifest><spine toc=\"ncx\"")
        if (header.text(DIRECTION) == "rtl") append(" page-progression-direction=\"rtl\"")
        append('>')
        chapters.forEach { append("<itemref idref=\"$it\"/>") }
        append("</spine></package>")
    }

private fun createContents(lines: List<ContentsLine>): String =
    buildString {
        append("<ncx xmlns=\"http://www.daisy.org/z3986/2005/ncx/\" version=\"2005-1\"><navMap>")
        val open = ArrayDeque<Int>()
        for (line in lines) {
            while (open.isNotEmpty() && open.last() >= line.level) {
                open.removeLast()
                append("</navPoint>")
            }
            open += line.level
            val address = chapterName(line.chapter) + line.anchor?.let { "#$it" }.orEmpty()
            append("<navPoint><navLabel><text>${escape(line.title)}</text></navLabel><content src=\"$address\"/>")
        }
        repeat(open.size) { append("</navPoint>") }
        append("</navMap></ncx>")
    }

/** Without what XML can't contain at all. */
private fun escape(text: String): String =
    text
        .filter { (it >= ' ' && it < '\uFFFE') || it == '\n' || it == '\t' }
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
