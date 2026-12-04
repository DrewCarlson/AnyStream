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
package anystream.client

import anystream.models.ServerAnnouncement
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.maps.shouldContainExactly
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo
import kotlin.time.Duration.Companion.seconds

private val loopback = InetAddress.getByName("127.0.0.1")

/**
 * Whether a packet for several receivers arrives over the loopback interface. The interface can claim to support it when it
 * doesn't: Linux usually has none there, and macOS drops the packets of sockets for IPv6, unless java.net.preferIPv4Stack is set.
 */
private val hasMulticast = runCatching {
    val network = NetworkInterface.getByInetAddress(loopback)
    MulticastSocket(0).use { socket ->
        val group = InetSocketAddress("224.0.0.251", socket.localPort)
        socket.networkInterface = network
        socket.soTimeout = 1000
        socket.joinGroup(group, network)
        socket.send(DatagramPacket(byteArrayOf(1), 1, group))
        socket.receive(DatagramPacket(ByteArray(1), 1))
    }
}.isSuccess

class ServerDiscoveryTest :
    FunSpec({
        fun read(
            vararg hosts: String,
            port: Int = 8888,
            text: Map<String, String> = emptyMap(),
        ) = readAnnouncement("Home", port, hosts.toList(), text)

        fun urls(vararg servers: FoundServer?) =
            servers
                .toList()
                .filterNotNull()
                .toServers()
                .map { it.urls }

        test("the public address is tried first, then IPv4 and IPv6") {
            val server = read("fd00::5", "192.168.1.5", text = mapOf("url" to "https://media.example.com/", "path" to "/"))
            urls(server) shouldContainExactly listOf(
                listOf("https://media.example.com", "http://192.168.1.5:8888", "http://[fd00::5]:8888"),
            )
        }

        test("a server without properties is found by its address") {
            read("10.0.0.2").shouldNotBeNull().name shouldBe "Home"
            urls(read("10.0.0.2")) shouldContainExactly listOf(listOf("http://10.0.0.2:8888"))
            urls(read("10.0.0.2", text = mapOf("path" to "/media/"))) shouldContainExactly
                listOf(listOf("http://10.0.0.2:8888/media"))
        }

        test("the networks of one server are combined, but not with a server that differs") {
            val text = mapOf("id" to "a", "name" to "Living room")
            val servers = listOfNotNull(
                read("192.168.1.5", text = text),
                read("10.0.0.5", text = text),
                read("10.0.0.6", text = text + ("url" to "https://other.example")),
                read("10.0.0.7", text = text + ("id" to "b")),
            ).toServers()
            servers.map { it.name }.distinct() shouldContainExactly listOf("Living room")
            servers.map { it.urls } shouldContainExactly listOf(
                listOf("http://10.0.0.7:8888"),
                listOf("http://192.168.1.5:8888", "http://10.0.0.5:8888"),
                listOf("https://other.example", "http://10.0.0.6:8888"),
            )
        }

        test("nothing is offered that can't be reached") {
            read().shouldBeNull()
            read("10.0.0.2", port = 0).shouldBeNull()
            read("10.0.0.2", port = 65536).shouldBeNull()
            read("fe80::1%en0", "fe80::1", "evil.example/", "10.0.0.2@evil.example").shouldBeNull()
        }

        test("what others announce is not trusted") {
            listOf(
                "javascript:alert(1)",
                "ftp://media.example.com",
                "https://user:secret@media.example.com",
                "https://good.example\\@evil.example",
                "https://media.example.com/?token=1",
                "https://media.example.com/#a",
                "https://media.example.com/a b",
                "https://",
                "https://" + "a".repeat(300),
            ).forEach { ServerAnnouncement.cleanUrl(it).shouldBeNull() }
            val server = read("10.0.0.2", text = mapOf("id" to "../a", "path" to "/a?b", "name" to "A\u202E\n\u0000B")).shouldNotBeNull()
            server.id.shouldBeNull()
            server.path shouldBe ""
            server.name shouldBe "AB"
            (1..100).mapNotNull { read("10.0.0.$it", text = mapOf("id" to "$it")) }.toServers().size shouldBe 20
        }

        test("names fit into the name of a service") {
            ServerAnnouncement.cleanName(" \n ") shouldBe "AnyStream"
            ServerAnnouncement.cleanName("a".repeat(100)) shouldBe "a".repeat(63)
            ServerAnnouncement.cleanName("ü".repeat(40)) shouldBe "ü".repeat(31)
            ServerAnnouncement.cleanName("\uD83C\uDFAC".repeat(20)) shouldBe "\uD83C\uDFAC".repeat(15)
        }

        test("a TXT record is read until it is broken") {
            val record = ByteArrayOutputStream()

            fun add(pair: String) {
                record.write(pair.encodeToByteArray().size)
                record.write(pair.encodeToByteArray())
            }
            add("Name=Küche=1")
            add("name=second")
            add("flag")
            add("")
            add("id=a")
            record.write(200)
            record.write("path=/".encodeToByteArray())
            readTextRecord(record.toByteArray()) shouldContainExactly mapOf("name" to "Küche=1", "id" to "a")
            readTextRecord(ByteArray(0)).size shouldBe 0
        }

        test("addresses of Apple systems are read") {
            readSocketAddress(byteArrayOf(16, 2, 0x22, 0xB8.toByte(), 192.toByte(), 168.toByte(), 1, 5)) shouldBe "192.168.1.5"
            val address = InetAddress.getByName("fd00::1:ab").address
            val ipv6 = readSocketAddress(byteArrayOf(28, 30, 0, 0, 0, 0, 0, 0) + address + ByteArray(4)).shouldNotBeNull()
            InetAddress.getByName(ipv6).address shouldBe address
            readSocketAddress(byteArrayOf(16, 2, 0)).shouldBeNull()
            readSocketAddress(ByteArray(0)).shouldBeNull()
        }

        test("a server is listed until it says goodbye").config(enabled = hasMulticast, timeout = 60.seconds) {
            val name = "Test ${System.nanoTime()}"
            JmDNS.create(loopback, "anystream-test").use { responder ->
                val info = ServiceInfo.create("_anystream._tcp.local.", name, 8123, 0, 0, mapOf("name" to name, "id" to "a"))
                responder.registerService(info)
                var hasEnded = false
                withTimeout(50.seconds) {
                    JmDnsServerDiscovery { listOf(loopback) }.servers().first { servers ->
                        val server = servers.find { it.name == name }
                        if (server != null && !hasEnded) {
                            server.urls shouldContainExactly listOf("http://127.0.0.1:8123")
                            hasEnded = true
                            responder.unregisterAllServices()
                        }
                        hasEnded && server == null
                    }
                }
            }
        }

        test("without a network nothing is found") {
            emptyList<FoundServer>().toServers().shouldBeEmpty()
        }
    })
