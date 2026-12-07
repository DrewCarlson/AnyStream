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
package anystream.service.dlna

import java.io.ByteArrayInputStream
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants
import javax.xml.stream.XMLStreamException
import javax.xml.stream.XMLStreamReader

private const val ENVELOPE =
    """<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">"""
private const val XML_DECLARATION = """<?xml version="1.0" encoding="utf-8"?>"""

internal class SoapRequest(
    val action: String,
    val arguments: Map<String, String>,
)

/** Answers a request with an error, the codes are those of UPnP. */
internal class UpnpException(
    val code: Int,
    override val message: String,
) : Exception(message) {
    companion object {
        fun invalidAction() = UpnpException(401, "Invalid Action")

        fun invalidArguments() = UpnpException(402, "Invalid Args")

        fun noSuchObject() = UpnpException(701, "No such object")

        fun invalidSearch() = UpnpException(708, "Unsupported or invalid search criteria")

        fun noSuchContainer() = UpnpException(710, "No such container")
    }
}

/** Null when [body] is no request, or has a document type, which could refer to files and addresses. */
internal fun parseSoap(body: ByteArray): SoapRequest? {
    val factory = XMLInputFactory.newDefaultFactory().apply {
        setProperty(XMLInputFactory.SUPPORT_DTD, false)
        setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
    }
    return try {
        factory.createXMLStreamReader(ByteArrayInputStream(body)).readRequest()
    } catch (_: XMLStreamException) {
        null
    }
}

/** The action is in the body of the envelope, and has the arguments as its children. */
private fun XMLStreamReader.readRequest(): SoapRequest? {
    val path = mutableListOf<String>()
    val text = StringBuilder()
    val arguments = mutableMapOf<String, String>()
    var action: String? = null
    while (hasNext()) {
        when (next()) {
            XMLStreamConstants.DTD, XMLStreamConstants.ENTITY_REFERENCE -> {
                return null
            }

            XMLStreamConstants.START_ELEMENT -> {
                path += localName
                text.clear()
                if (path.size == 3 && path[1] == "Body" && action == null) action = localName
            }

            XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA, XMLStreamConstants.SPACE -> {
                text.append(getText())
            }

            XMLStreamConstants.END_ELEMENT -> {
                if (path.size == 4 && path[1] == "Body") arguments[localName] = text.toString()
                path.removeAt(path.lastIndex)
            }
        }
    }
    return action?.let { SoapRequest(it, arguments) }
}

/** @param service the type of the service that has the action. */
internal fun soapResponse(
    service: String,
    action: String,
    arguments: List<Pair<String, Any>>,
): String =
    buildString {
        append(XML_DECLARATION, ENVELOPE, "<s:Body>")
        append("<u:", action, "Response xmlns:u=\"", service, "\">")
        arguments.forEach { (name, value) -> appendElement(name, value) }
        append("</u:", action, "Response></s:Body></s:Envelope>")
    }

internal fun soapFault(error: UpnpException): String =
    buildString {
        append(XML_DECLARATION, ENVELOPE, "<s:Body><s:Fault><faultcode>s:Client</faultcode><faultstring>UPnPError</faultstring>")
        append("<detail><UPnPError xmlns=\"urn:schemas-upnp-org:control-1-0\">")
        appendElement("errorCode", error.code)
        appendElement("errorDescription", error.message)
        append("</UPnPError></detail></s:Fault></s:Body></s:Envelope>")
    }

/** Nothing is added without a [value], attributes without one are left out. */
internal fun StringBuilder.appendElement(
    name: String,
    value: Any?,
    vararg attributes: Pair<String, Any?>,
) {
    if (value == null) return
    append('<', name)
    attributes.forEach { (key, attribute) ->
        if (attribute != null) append(' ', key, "=\"", escapeXml(attribute.toString()), '"')
    }
    append('>', escapeXml(value.toString()), "</", name, '>')
}

/** Leaves out characters that XML can't have, a TV would reject the whole list because of one. */
internal fun escapeXml(text: String): String =
    buildString(text.length) {
        text.codePoints().forEach { code ->
            when (code) {
                '&'.code -> append("&amp;")
                '<'.code -> append("&lt;")
                '>'.code -> append("&gt;")
                '"'.code -> append("&quot;")
                '\''.code -> append("&apos;")
                0x9, 0xA, 0xD, in 0x20..0xD7FF, in 0xE000..0xFFFD, in 0x10000..0x10FFFF -> appendCodePoint(code)
            }
        }
    }
