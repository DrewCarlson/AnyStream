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
package anystream.service.opds

import anystream.models.MetadataId
import anystream.models.api.Book
import anystream.models.api.BookFile
import anystream.models.api.BookFormat
import anystream.service.dlna.appendElement
import anystream.service.dlna.escapeXml
import io.ktor.http.encodeURLPathPart
import kotlin.time.Clock
import kotlin.time.Instant

const val OPDS_PATH = "/opds"

/** The types are written like this in the specification, some apps compare them as a text. */
const val NAVIGATION_TYPE = "application/atom+xml;profile=opds-catalog;kind=navigation"
const val ACQUISITION_TYPE = "application/atom+xml;profile=opds-catalog;kind=acquisition"
const val SEARCH_TYPE = "application/opensearchdescription+xml"

/** Of every file with this format, whatever its extension is. */
private const val MOBI_TYPE = "application/x-mobipocket-ebook"
private const val XML_DECLARATION = "<?xml version=\"1.0\" encoding=\"UTF-8\"?>"
private const val FEED_START =
    "<feed xmlns=\"http://www.w3.org/2005/Atom\" xmlns:dcterms=\"http://purl.org/dc/terms/\" " +
        "xmlns:opds=\"http://opds-spec.org/2010/catalog\" xmlns:pse=\"http://vaemendis.net/opds-pse/ns\">"
private const val THUMBNAIL_WIDTH = 300

/** One page of an OPDS 1.2 catalog. All paths are from the root of the server, so they also work behind a proxy. */
class OpdsFeed(
    val title: String,
    val path: String,
    val entries: List<OpdsEntry>,
    val hasBooks: Boolean = false,
    val previousPath: String? = null,
    val nextPath: String? = null,
)

sealed interface OpdsEntry

/** Leads to another feed. */
class OpdsFolder(
    val title: String,
    val path: String,
    val hasBooks: Boolean = false,
    val text: String? = null,
    val coverId: MetadataId? = null,
) : OpdsEntry

class OpdsBook(
    val book: Book,
    val files: List<BookFile>,
    val description: String,
    val updatedAt: Instant,
) : OpdsEntry

val BookFile.contentType: String
    get() = when (format) {
        BookFormat.EPUB -> if (isConverted) MOBI_TYPE else "application/epub+zip"
        BookFormat.COMIC -> "application/vnd.comicbook+zip"
        BookFormat.PDF -> "application/pdf"
    }

fun OpdsFeed.toXml(now: Instant = Clock.System.now()): String =
    buildString {
        append(XML_DECLARATION, FEED_START)
        appendElement("id", "urn:anystream:$path")
        appendElement("title", title)
        appendElement("updated", now)
        append("<author><name>AnyStream</name></author>")
        appendLink("self", path, typeOf(hasBooks))
        appendLink("start", OPDS_PATH, NAVIGATION_TYPE)
        appendLink("search", "$OPDS_PATH/search.xml", SEARCH_TYPE)
        previousPath?.let { appendLink("previous", it, typeOf(hasBooks)) }
        nextPath?.let { appendLink("next", it, typeOf(hasBooks)) }
        entries.forEach { entry ->
            append("<entry>")
            when (entry) {
                is OpdsFolder -> appendFolder(entry, now)
                is OpdsBook -> appendBook(entry)
            }
            append("</entry>")
        }
        append("</feed>")
    }

/** Tells apps how to search. */
fun createSearchDescription(): String =
    buildString {
        append(XML_DECLARATION, "<OpenSearchDescription xmlns=\"http://a9.com/-/spec/opensearch/1.1/\">")
        appendElement("ShortName", "AnyStream")
        appendElement("Description", "Search books and comics")
        appendElement("InputEncoding", "UTF-8")
        append("<Url type=\"$ACQUISITION_TYPE\" template=\"$OPDS_PATH/search?q={searchTerms}\"/></OpenSearchDescription>")
    }

private fun typeOf(hasBooks: Boolean) = if (hasBooks) ACQUISITION_TYPE else NAVIGATION_TYPE

private fun StringBuilder.appendFolder(
    folder: OpdsFolder,
    now: Instant,
) {
    appendElement("id", "urn:anystream:${folder.path}")
    appendElement("title", folder.title)
    appendElement("updated", now)
    appendElement("content", folder.text, "type" to "text")
    appendLink("subsection", folder.path, typeOf(folder.hasBooks))
    folder.coverId?.let { appendCover(it) }
}

private fun StringBuilder.appendBook(entry: OpdsBook) {
    val book = entry.book
    val path = "$OPDS_PATH/books/${book.id.value}"
    appendElement("id", "urn:anystream:book:${book.id.value}")
    appendElement("title", book.title)
    appendElement("updated", entry.updatedAt)
    book.author?.let {
        append("<author>")
        appendElement("name", it)
        append("</author>")
    }
    appendElement("dcterms:issued", book.year)
    val series = book.series?.let { series -> book.number?.let { "$series #$it" } ?: series }
    val text = listOfNotNull(series, entry.description.ifBlank { null }).joinToString("\n\n")
    appendElement("summary", text.ifEmpty { null }, "type" to "text")
    book.coverId?.let { appendCover(it) }
    entry.files.forEach { file ->
        appendLink(
            "http://opds-spec.org/acquisition",
            "$path/files/${file.mediaLinkId.value}/${file.name.encodeURLPathPart()}",
            file.contentType,
            "title" to file.label,
            "length" to file.sizeBytes,
        )
        if (file.format == BookFormat.COMIC && file.length > 0) {
            appendLink(
                "http://vaemendis.net/opds-pse/stream",
                "$path/pages/${file.mediaLinkId.value}/{pageNumber}",
                "image/jpeg",
                "pse:count" to file.length,
                // The first page of the address is 0, but here it is 1.
                "pse:lastRead" to book.progress?.takeIf { it.mediaLinkId == file.mediaLinkId }?.run { position + 1 },
            )
        }
    }
}

private fun StringBuilder.appendCover(bookId: MetadataId) {
    val path = "$OPDS_PATH/books/${bookId.value}/cover"
    appendLink("http://opds-spec.org/image", path, "image/jpeg")
    appendLink("http://opds-spec.org/image/thumbnail", "$path?width=$THUMBNAIL_WIDTH", "image/jpeg")
}

private fun StringBuilder.appendLink(
    relation: String,
    path: String,
    type: String,
    vararg attributes: Pair<String, Any?>,
) {
    append("<link")
    listOf("rel" to relation, "href" to path, "type" to type, *attributes).forEach { (name, value) ->
        if (value != null) append(' ', name, "=\"", escapeXml(value.toString()), '"')
    }
    append("/>")
}
