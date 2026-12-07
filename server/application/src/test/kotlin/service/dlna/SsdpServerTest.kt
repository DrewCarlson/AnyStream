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

import anystream.config.AnyStreamConfig
import anystream.db.SettingsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.util.HomeNetwork
import anystream.util.TrustedProxies
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldStartWith
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jooq.DSLContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.UUID
import kotlin.time.Duration.Companion.seconds

class SsdpServerTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val home by bindForTest({ HomeNetwork(SettingsDao(db), TrustedProxies(AnyStreamConfig())) })
        val id = UUID.fromString("7e0a4bd5-6d5f-4a3b-9b59-0d3c6b7f0f11")

        fun search(
            target: String,
            man: String = "\"ssdp:discover\"",
            wait: String = "MX: 0\r\n",
        ) = "M-SEARCH * HTTP/1.1\r\nHost: 239.255.255.250:1900\r\nMan: $man\r\n${wait}ST: $target\r\n\r\n"

        test("searches are read") {
            parseSearch(search("ssdp:all")).shouldNotBeNull().run {
                target shouldBe "ssdp:all"
                maxDelaySeconds shouldBe 0
            }
            parseSearch(search("ssdp:all", wait = "MX: 120\r\n"))?.maxDelaySeconds shouldBe 3
            parseSearch(search("ssdp:all", wait = "MX: soon\r\n"))?.maxDelaySeconds shouldBe 1
            parseSearch(search("ssdp:all", man = "other")).shouldBeNull()
            parseSearch("NOTIFY * HTTP/1.1\r\nNTS: ssdp:alive\r\n\r\n").shouldBeNull()
            parseSearch("").shouldBeNull()
        }

        test("only what is searched for is answered") {
            fun answers(target: String) = createAnswers(SsdpSearch(target, 0), id) { "http://127.0.0.1/x" }
            answers("ssdp:all") shouldHaveSize 5
            answers("urn:schemas-upnp-org:device:MediaServer:1").single().run {
                shouldStartWith("HTTP/1.1 200 OK\r\n")
                shouldContain("\r\nLOCATION: http://127.0.0.1/x\r\n")
                shouldContain("\r\nUSN: uuid:$id::urn:schemas-upnp-org:device:MediaServer:1\r\n")
            }
            answers("uuid:$id").single() shouldContain "\r\nUSN: uuid:$id\r\n"
            answers("urn:schemas-upnp-org:device:MediaRenderer:1").shouldBeEmpty()
            answers("uuid:${UUID.randomUUID()}").shouldBeEmpty()
        }

        test("the server announces its start and end") {
            createAnnouncements(id, "http://127.0.0.1/x", isAlive = true).forEach { it shouldContain "\r\nNTS: ssdp:alive\r\n" }
            createAnnouncements(id, "http://127.0.0.1/x", isAlive = false).forEach { it shouldContain "\r\nNTS: ssdp:byebye\r\n" }
        }

        test("a search from the home network is answered with the address of the server there") {
            val loopback = InetAddress.getByName("127.0.0.1")
            val port = DatagramSocket(0, loopback).use { it.localPort }
            val device = DlnaDevice(tempdir().toPath())
            val server = SsdpServer(AnyStreamConfig(port = 8123), mockk(), device, home, mockk(), port)

            fun ask(): String? =
                DatagramSocket(0, loopback).use { socket ->
                    socket.soTimeout = 500
                    val message = search("upnp:rootdevice").toByteArray()
                    socket.send(DatagramPacket(message, message.size, loopback, port))
                    val answer = DatagramPacket(ByteArray(2048), 2048)
                    runCatching { socket.receive(answer) }.map { String(answer.data, 0, answer.length) }.getOrNull()
                }
            withContext(Dispatchers.IO) {
                val job = launch { server.serve(listOf(loopback)) }
                eventually(10.seconds) {
                    val answer = ask().shouldNotBeNull()
                    answer shouldContain "\r\nLOCATION: http://127.0.0.1:8123/api/dlna/description.xml\r\n"
                    answer shouldContain "uuid:${device.id}"
                }
                db.execute("UPDATE setting SET value = '10.0.0.0/8' WHERE key = 'streaming.local_networks'")
                ask().shouldBeNull()
                job.cancelAndJoin()
            }
        }

        test("the device keeps its id") {
            val folder = tempdir().toPath()
            DlnaDevice(folder).id shouldBe DlnaDevice(folder).id
        }
    })
