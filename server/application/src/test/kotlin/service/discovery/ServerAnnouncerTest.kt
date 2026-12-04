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
package anystream.service.discovery

import anystream.config.AnyStreamConfig
import anystream.db.SettingsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import anystream.db.tables.references.SETTING
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.maps.shouldNotContainKey
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList
import javax.jmdns.JmDNS
import kotlin.time.Duration.Companion.milliseconds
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

private class FakeAnnouncement(
    val address: InetAddress,
    override val server: AnnouncedServer,
) : Announcement {
    @Volatile
    override var hasFailed = false

    @Volatile
    var isClosed = false

    override fun close() {
        isClosed = true
    }
}

class ServerAnnouncerTest :
    FunSpec({
        val db by bindTestDatabase()
        val settings by bindForTest({ SettingsDao(db) })
        val home = InetAddress.getByName("192.168.1.5")
        val office = InetAddress.getByName("10.0.0.5")

        fun set(
            key: String,
            value: String,
        ) {
            db
                .update(SETTING)
                .set(SETTING.VALUE, value)
                .where(SETTING.KEY.eq(key))
                .execute() shouldBe 1
        }

        /** Runs [block] beside the announcer, with nothing on the network. */
        suspend fun announcing(
            config: AnyStreamConfig = AnyStreamConfig(port = 8123, baseUrl = null),
            findAddresses: (String) -> List<InetAddress> = { listOf(home) },
            onAnnounce: (InetAddress) -> Unit = {},
            block: suspend (made: List<FakeAnnouncement>, announcer: Job) -> Unit,
        ) = coroutineScope {
            val made = CopyOnWriteArrayList<FakeAnnouncement>()
            val announcer = ServerAnnouncer(config, settings, 20.milliseconds, findAddresses) { address, server ->
                onAnnounce(address)
                FakeAnnouncement(address, server).also { made += it }
            }
            val job = launch(Dispatchers.Default) { announcer.run() }
            try {
                block(made, job)
            } finally {
                job.cancelAndJoin()
            }
        }

        test("the server is announced with its name, port and public address until it stops") {
            set("discovery.name", "Living room")
            announcing(AnyStreamConfig(port = 8123, baseUrl = "https://media.example.com/")) { made, announcer ->
                eventually(10.seconds) { made shouldHaveSize 1 }
                delay(100.milliseconds)
                val announcement = made.single()
                announcement.address shouldBe home
                announcement.server.name shouldBe "Living room"
                announcement.server.port shouldBe 8123
                announcement.server.properties["name"] shouldBe "Living room"
                announcement.server.properties["path"] shouldBe "/"
                announcement.server.properties["url"] shouldBe "https://media.example.com"
                announcement.isClosed shouldBe false
                announcer.cancelAndJoin()
                announcement.isClosed shouldBe true
            }
        }

        test("an address with a password isn't announced") {
            announcing(AnyStreamConfig(baseUrl = "https://user:secret@media.example.com")) { made, _ ->
                eventually(10.seconds) { made shouldHaveSize 1 }
                made.single().server.properties shouldNotContainKey "url"
            }
        }

        test("another name is used, and switching it off ends the announcement") {
            announcing { made, _ ->
                eventually(10.seconds) { made.single().server.name shouldBe "AnyStream" }
                set("discovery.name", "Kitchen")
                eventually(10.seconds) {
                    made.map { it.server.name to it.isClosed } shouldBe listOf("AnyStream" to true, "Kitchen" to false)
                }
                set("discovery.enabled", "false")
                eventually(10.seconds) { made.last().isClosed shouldBe true }
                delay(100.milliseconds)
                made shouldHaveSize 2
                set("discovery.enabled", "true")
                eventually(10.seconds) { made shouldHaveSize 3 }
            }
        }

        test("it follows the addresses of the computer") {
            var addresses = listOf(home)
            announcing(findAddresses = { addresses }) { made, _ ->
                eventually(10.seconds) { made shouldHaveSize 1 }
                addresses = listOf(home, office)
                eventually(10.seconds) { made shouldHaveSize 2 }
                made.map { it.server }.distinct() shouldHaveSize 1
                addresses = listOf(office)
                eventually(10.seconds) { made.map { it.address to it.isClosed } shouldBe listOf(home to true, office to false) }
            }
        }

        test("an announcement also ends when the server stops while the addresses change") {
            var stopping: Job? = null
            announcing(findAddresses = { if (stopping?.cancel() == null) listOf(home) else emptyList() }) { made, announcer ->
                eventually(10.seconds) { made shouldHaveSize 1 }
                stopping = announcer
                announcer.join()
                made.single().isClosed shouldBe true
            }
        }

        test("failures are survived, and tried again") {
            var failures = 2
            var hasNetwork = false
            announcing(
                findAddresses = { if (hasNetwork) listOf(home, office) else throw IOException("No network") },
                onAnnounce = { if (it == home && failures-- > 0) throw IOException("Port in use") },
            ) { made, announcer ->
                delay(100.milliseconds)
                announcer.isActive shouldBe true
                made.shouldBeEmpty()
                hasNetwork = true
                // One address must not wait for the other.
                eventually(10.seconds) { made.map { it.address } shouldContainExactlyInAnyOrder listOf(home, office) }

                made.first().hasFailed = true
                eventually(10.seconds) { made shouldHaveSize 3 }
                made.first().isClosed shouldBe true
                made.last().address shouldBe made.first().address
            }
        }

        test("a server that only listens to its own computer isn't announced") {
            findNetworkAddresses("127.0.0.1").shouldBeEmpty()
            findNetworkAddresses("::1").shouldBeEmpty()
        }

        test("it can be found with DNS-SD").config(enabled = hasMulticast, timeout = 60.seconds) {
            val name = "Test 1.0 ${System.nanoTime()}"
            set("discovery.name", name)
            val announcer = ServerAnnouncer(AnyStreamConfig(port = 8123), settings, findAddresses = { listOf(loopback) })
            coroutineScope {
                val job = launch(Dispatchers.Default) { announcer.run() }
                try {
                    JmDNS.create(loopback, "anystream-test").use { browser ->
                        eventually(40.seconds) {
                            val found = browser.list("_anystream._tcp.local.", 1000).single { it.getPropertyString("name") == name }
                            found.port shouldBe 8123
                            found.name shouldBe name.replace('.', ' ')
                            found.inetAddresses.toList() shouldBe listOf(loopback)
                        }
                    }
                } finally {
                    job.cancelAndJoin()
                }
            }
        }
    })
