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
package anystream.books

import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException

private const val MAX_DEPTH = 200
private const val MAX_ELEMENTS = 500_000

/** Without document types nothing can refer to other files or expand to a huge text. */
private val factory = XMLInputFactory.newDefaultFactory().apply {
    setProperty(XMLInputFactory.SUPPORT_DTD, false)
    setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    setXMLResolver { _, _, _, _ -> throw XMLStreamException("External entities are not allowed") }
}

/** The names are without their [namespace]. */
internal class XmlElement(
    val name: String,
    val namespace: String?,
    private val attributes: Map<String, String>,
) {
    /** Elements and texts. */
    private val nodes = mutableListOf<Any>()

    val children: List<XmlElement> get() = nodes.filterIsInstance<XmlElement>()

    /** Of this element and those in it, null when it is blank. */
    val text: String? get() = buildString { appendText(this) }.replace(WHITESPACE, " ").trim().ifEmpty { null }

    operator fun get(attribute: String): String? = attributes[attribute]?.trim()?.ifEmpty { null }

    fun child(name: String): XmlElement? = children.find { it.name == name }

    fun children(name: String): List<XmlElement> = children.filter { it.name == name }

    /** At any depth, in the order of the document. */
    fun all(name: String): Sequence<XmlElement> =
        sequence {
            children.forEach { child ->
                if (child.name == name) yield(child)
                yieldAll(child.all(name))
            }
        }

    fun add(node: Any) {
        nodes += node
    }

    private fun appendText(target: StringBuilder) {
        nodes.forEach { if (it is XmlElement) it.appendText(target) else target.append(it) }
    }
}

/** The root element of a document, null when it isn't valid. */
internal fun readXml(bytes: ByteArray): XmlElement? {
    val open = ArrayDeque<XmlElement>()
    var root: XmlElement? = null
    var count = 0
    return try {
        val reader = synchronized(factory) { factory.createXMLStreamReader(bytes.inputStream()) }
        while (reader.hasNext()) {
            when (reader.next()) {
                XMLStreamConstants.START_ELEMENT -> {
                    if (open.size >= MAX_DEPTH || ++count > MAX_ELEMENTS) return null
                    val attributes = (0 until reader.attributeCount).associate {
                        reader.getAttributeLocalName(it) to reader.getAttributeValue(it)
                    }
                    val element = XmlElement(reader.localName, reader.namespaceURI, attributes)
                    open.lastOrNull()?.add(element)
                    if (root == null) root = element
                    open += element
                }

                XMLStreamConstants.END_ELEMENT -> {
                    open.removeLast()
                }

                XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                    open.lastOrNull()?.add(reader.text)
                }

                // One that isn't declared, the text would be incomplete.
                XMLStreamConstants.ENTITY_REFERENCE -> {
                    return null
                }
            }
        }
        root
    } catch (_: XMLStreamException) {
        null
    }
}

internal val WHITESPACE = Regex("\\s+")
