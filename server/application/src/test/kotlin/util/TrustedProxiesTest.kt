/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.util

import anystream.config.AnyStreamConfig
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import org.slf4j.LoggerFactory

class TrustedProxiesTest :
    FunSpec({
        fun proxies(vararg networks: String) = TrustedProxies(AnyStreamConfig(network = AnyStreamConfig.NetworkConfig(networks.toList())))

        val default = TrustedProxies(AnyStreamConfig())

        listOf(
            Triple("nobody forwarded it", "203.0.113.5" to listOf(), "203.0.113.5"),
            Triple("the client writes the header itself", "203.0.113.5" to listOf("198.51.100.1"), "203.0.113.5"),
            Triple("a proxy at home", "172.18.0.2" to listOf("203.0.113.5"), "203.0.113.5"),
            Triple(
                "a client that writes the header in front of a proxy",
                "172.18.0.2" to listOf("198.51.100.1, 203.0.113.5"),
                "203.0.113.5",
            ),
            Triple("a header line of each", "172.18.0.2" to listOf("198.51.100.1", "203.0.113.5"), "203.0.113.5"),
            Triple("two proxies", "127.0.0.1" to listOf("203.0.113.5, 10.0.0.7"), "203.0.113.5"),
            Triple("a client at home", "172.18.0.2" to listOf("192.168.1.20"), "192.168.1.20"),
            Triple("an unknown previous address", "172.18.0.2" to listOf("203.0.113.5, unknown"), "172.18.0.2"),
            Triple("a name, which must not be looked up", "172.18.0.2" to listOf("evil.example"), "172.18.0.2"),
            Triple("numbers that are no address", "172.18.0.2" to listOf("999.1.1.1"), "172.18.0.2"),
            Triple("an address with a port", "172.18.0.2" to listOf("203.0.113.5:1234"), "203.0.113.5"),
            Triple("IPv6", "0:0:0:0:0:0:0:1" to listOf("[2001:db8::1]:443"), "2001:db8:0:0:0:0:0:1"),
            Triple("IPv4 in IPv6", "::ffff:172.18.0.2" to listOf("::ffff:203.0.113.5"), "203.0.113.5"),
        ).forEach { (name, request, client) ->
            test("the client address with $name") {
                default.clientAddress(request.first, request.second).address shouldBe client
            }
        }

        test("who sent the address, and whether many can share it or it can be invented") {
            val listed = proxies("172.18.0.2", "203.0.113.9")
            listOf(
                default.clientAddress("203.0.113.5", listOf("198.51.100.1")) to ClientAddress("203.0.113.5"),
                default.clientAddress("172.18.0.2", emptyList()) to ClientAddress("172.18.0.2", isShared = true),
                default.clientAddress("172.18.0.2", listOf("203.0.113.5")) to
                    ClientAddress("203.0.113.5", forwardedBy = "172.18.0.2", canBeInvented = true),
                default.clientAddress("172.18.0.2", listOf("10.0.0.7")) to
                    ClientAddress("10.0.0.7", forwardedBy = "172.18.0.2", isShared = true, canBeInvented = true),
                listed.clientAddress("172.18.0.2", listOf("203.0.113.5")) to ClientAddress("203.0.113.5", forwardedBy = "172.18.0.2"),
                listed.clientAddress("172.17.0.1", listOf("203.0.113.5")) to ClientAddress("172.17.0.1", isShared = true),
                listed.clientAddress("203.0.113.9", emptyList()) to ClientAddress("203.0.113.9", isShared = true),
            ).forEach { (actual, expected) -> actual shouldBe expected }
        }

        test("a proxy that hides who sent the request is known") {
            val address = HttpHeaders.XForwardedFor
            val url = HttpHeaders.XForwardedProto to listOf("https")
            listOf(
                Triple("192.168.1.20", headersOf(), false),
                Triple("172.18.0.2", headersOf(url, address to listOf("192.168.1.20")), false),
                Triple("127.0.0.1", headersOf(url, address to listOf("127.0.0.1")), false),
                Triple("172.18.0.2", headersOf("X-Real-IP" to listOf("192.168.1.20"), address to listOf("192.168.1.20")), false),
                Triple("172.18.0.2", headersOf(url), true),
                Triple("172.18.0.2", headersOf("X-Real-IP", "192.168.1.20"), true),
                Triple("172.18.0.2", headersOf(address, "unknown"), true),
                Triple("172.18.0.2", headersOf(address, "192.168.1.20, unknown"), true),
            ).forEach { (peer, headers, isProxy) -> default.clientAddress(peer, headers).isProxy shouldBe isProxy }
            // Not listed, so what it sends isn't believed.
            val listed = proxies("172.18.0.2")
            listed.clientAddress("172.18.0.3", headersOf(address, "192.168.1.20")).isProxy shouldBe true
            listed.clientAddress("172.18.0.3", headersOf(url)).isProxy shouldBe true
            listed.clientAddress("172.18.0.3", headersOf(HttpHeaders.Via, "1.1 proxy")).isProxy shouldBe true
            listed.clientAddress("172.18.0.3", headersOf()).isProxy shouldBe false
        }

        test("a proxy that isn't set up correctly is logged once") {
            val messages = ListAppender<ILoggingEvent>().apply { start() }
            val logger = LoggerFactory.getLogger(TrustedProxies::class.java) as Logger
            logger.addAppender(messages)
            try {
                val proxies = TrustedProxies(AnyStreamConfig())
                val url = headersOf(HttpHeaders.XForwardedProto, "https")
                proxies.warnAboutHeaders("192.168.1.20", headersOf())
                proxies.warnAboutHeaders("172.18.0.2", headersOf(HttpHeaders.XForwardedFor, "203.0.113.5"))
                messages.list.shouldBeEmpty()

                repeat(2) { proxies.warnAboutHeaders("100.64.0.7", url) }
                repeat(2) { proxies.warnAboutHeaders("172.18.0.2", url) }

                val (untrusted, missing) = messages.list.map { it.formattedMessage }.also { it shouldHaveSize 2 }
                untrusted shouldContain "100.64.0.7"
                untrusted shouldContain "TRUSTED_PROXIES"
                missing shouldContain "172.18.0.2 doesn't send X-Forwarded-For"
            } finally {
                logger.detachAppender(messages)
            }
        }

        listOf("X-Real-IP", HttpHeaders.Forwarded, HttpHeaders.Via).forEach { name ->
            test("a proxy that only sends $name is logged") {
                val messages = ListAppender<ILoggingEvent>().apply { start() }
                val logger = LoggerFactory.getLogger(TrustedProxies::class.java) as Logger
                logger.addAppender(messages)
                try {
                    TrustedProxies(AnyStreamConfig()).warnAboutHeaders("127.0.0.1", headersOf(name, "203.0.113.5"))
                    messages.list.single().formattedMessage shouldContain "127.0.0.1 doesn't send X-Forwarded-For"
                } finally {
                    logger.detachAppender(messages)
                }
            }
        }

        test("only the configured proxies are trusted") {
            val configured = proxies("203.0.113.0/25", "2001:db8::/33", "10.0.0.2")
            val forwarded = listOf("198.51.100.1")

            listOf("203.0.113.127", "2001:db8:7fff::1", "10.0.0.2").forEach {
                configured.clientAddress(it, forwarded).address shouldBe "198.51.100.1"
            }
            listOf("203.0.113.128", "2001:db8:8000:0:0:0:0:1", "10.0.0.3", "127.0.0.1").forEach {
                configured.clientAddress(it, forwarded).address shouldBe it
            }
            proxies().clientAddress("127.0.0.1", forwarded).address shouldBe "127.0.0.1"
        }

        test("a network that can't be understood stops the server") {
            listOf("proxy.local", "10.0.0.0/33", "10.0.0/8", "10.0.0.0/", "", "::/129").forEach {
                shouldThrow<IllegalArgumentException> { proxies(it) }
            }
        }
    })
