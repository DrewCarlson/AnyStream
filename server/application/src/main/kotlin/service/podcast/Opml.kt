/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.service.podcast

import anystream.books.readXml
import java.io.StringWriter
import javax.xml.stream.XMLOutputFactory

/** A feed in a list that apps for podcasts exchange. */
internal data class OpmlFeed(
    val url: String,
    val title: String,
)

/** Also those in folders. Null when it isn't a list of feeds. */
internal fun readOpml(bytes: ByteArray): List<OpmlFeed>? {
    val root = readXml(bytes)?.takeIf { it.name.equals("opml", ignoreCase = true) } ?: return null
    return root
        .all("outline")
        .mapNotNull { outline ->
            val url = (outline["xmlUrl"] ?: outline["xmlurl"])?.let(::parseFeedAddress) ?: return@mapNotNull null
            OpmlFeed(url, (outline["title"] ?: outline["text"])?.toPlainText() ?: url)
        }.distinctBy(OpmlFeed::url)
        .toList()
}

internal fun writeOpml(feeds: List<OpmlFeed>): String {
    val text = StringWriter()
    XMLOutputFactory.newDefaultFactory().createXMLStreamWriter(text).run {
        writeStartDocument("UTF-8", "1.0")
        writeStartElement("opml")
        writeAttribute("version", "2.0")
        writeStartElement("head")
        writeStartElement("title")
        writeCharacters("Podcasts from AnyStream")
        writeEndElement()
        writeEndElement()
        writeStartElement("body")
        feeds.forEach { feed ->
            writeEmptyElement("outline")
            writeAttribute("type", "rss")
            writeAttribute("text", feed.title)
            writeAttribute("title", feed.title)
            writeAttribute("xmlUrl", feed.url)
        }
        writeEndElement()
        writeEndElement()
        writeEndDocument()
        close()
    }
    return text.toString()
}
