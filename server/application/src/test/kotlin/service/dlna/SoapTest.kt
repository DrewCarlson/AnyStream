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

import anystream.models.SubtitleCue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import java.io.ByteArrayInputStream
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class SoapTest :
    FunSpec({
        fun envelope(
            body: String,
            start: String = "",
        ) = """<?xml version="1.0"?>$start<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/">""" +
            "<s:Body>$body</s:Body></s:Envelope>"

        fun parseXml(text: String) =
            DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(ByteArrayInputStream(text.toByteArray()))

        test("an action is read with its arguments") {
            val request = parseSoap(
                envelope(
                    """<u:Browse xmlns:u="urn:x"><ObjectID>0</ObjectID><Filter></Filter>
                    <SearchCriteria>dc:title contains &quot;a &amp; b&quot;</SearchCriteria></u:Browse>""",
                ).toByteArray(),
            ).shouldNotBeNull()
            request.action shouldBe "Browse"
            request.arguments shouldBe mapOf("ObjectID" to "0", "Filter" to "", "SearchCriteria" to "dc:title contains \"a & b\"")
        }

        test("entities and other files are never read") {
            val action = """<u:Browse xmlns:u="urn:x"><ObjectID>&secret;</ObjectID></u:Browse>"""
            listOf(
                """<!DOCTYPE x [<!ENTITY secret SYSTEM "file:///etc/passwd">]>""",
                """<!DOCTYPE x [<!ENTITY secret "expanded">]>""",
                """<!DOCTYPE x SYSTEM "http://127.0.0.1:1/x.dtd">""",
                "",
            ).forEach { parseSoap(envelope(action, start = it).toByteArray()).shouldBeNull() }
        }

        test("what is no request is refused") {
            listOf("", "text", "<a>", "<a/>", envelope("")).forEach { parseSoap(it.toByteArray()).shouldBeNull() }
        }

        test("titles with any characters stay valid XML") {
            val title = "Tom & \"Jerry\" <1>\u0000\u0008\uFFFF \uD83D\uDE00 l'\u00E9t\u00E9 \uD800!"
            val response = soapResponse(CONTENT_DIRECTORY, "Browse", listOf("Result" to title, "TotalMatches" to 3))
            val document = parseXml(response)
            document.getElementsByTagName("Result").item(0).textContent shouldBe "Tom & \"Jerry\" <1> \uD83D\uDE00 l'\u00E9t\u00E9 !"
            document.getElementsByTagName("TotalMatches").item(0).textContent shouldBe "3"
            document.getElementsByTagName("u:BrowseResponse").length shouldBe 1
        }

        test("errors have the code of UPnP") {
            val document = parseXml(soapFault(UpnpException.noSuchObject()))
            document.getElementsByTagName("errorCode").item(0).textContent shouldBe "701"
        }

        test("subtitles are converted without the markup that SubRip doesn't know") {
            val text = listOf(
                SubtitleCue(1.5.seconds, 2.seconds, "<i>A</i> &amp; <c.yellow>B</c> &lt;3"),
                SubtitleCue(1.hours + 5.milliseconds, 1.hours + 1.seconds, "C"),
            ).toSubRip()
            text shouldContain "1\r\n00:00:01,500 --> 00:00:02,000\r\n<i>A</i> & B <3\r\n\r\n"
            text shouldContain "2\r\n01:00:00,005 --> 01:00:01,000\r\nC\r\n\r\n"
            text shouldNotContain "yellow"
        }

        test("joined packets are numbered continuously for each stream") {
            fun packet(
                pid: Int,
                number: Int,
                hasPayload: Boolean = true,
            ) = ByteArray(188).also {
                it[0] = 0x47
                it[1] = (0x40 or (pid shr 8)).toByte()
                it[2] = pid.toByte()
                it[3] = ((if (hasPayload) 0x10 else 0x20) or number).toByte()
            }
            val packets = packet(0x100, 7) + packet(0x101, 3) + packet(0x100, 7) + packet(0x100, 9, hasPayload = false) + packet(0x100, 1)
            val numbers = PacketNumbers()
            numbers.renumber(packets, packets.size)
            packets.toList().chunked(188).map { it[3].toInt() } shouldBe listOf(0x10, 0x10, 0x11, 0x21, 0x12)
            repeat(20) { numbers.renumber(packets, 188) }
            packets[3].toInt() shouldBe 0x10 + (2 + 20) % 16
            packets[1].toInt() shouldBe 0x41
        }
    })
