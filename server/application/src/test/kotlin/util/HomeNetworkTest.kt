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
package anystream.util

import anystream.config.AnyStreamConfig
import anystream.db.SettingsDao
import anystream.db.bindForTest
import anystream.db.bindTestDatabase
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.headersOf
import org.jooq.DSLContext

class HomeNetworkTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()
        val settings by bindForTest({ SettingsDao(db) })
        val forwardedFor = HttpHeaders.XForwardedFor

        fun proxies(vararg networks: String) = TrustedProxies(AnyStreamConfig(network = AnyStreamConfig.NetworkConfig(networks.toList())))

        suspend fun check(
            isAtHome: Boolean,
            peer: String,
            headers: Headers = headersOf(),
            proxies: TrustedProxies = TrustedProxies(AnyStreamConfig()),
        ) = withClue("$peer $headers") {
            HomeNetwork(settings, proxies).isAtHome(proxies.clientAddress(peer, headers)) shouldBe isAtHome
        }

        fun setNetworks(value: String) = db.execute("UPDATE setting SET value = ? WHERE key = 'streaming.local_networks'", value) shouldBe 1

        test("private addresses are at home") {
            listOf("192.168.1.20", "10.1.2.3", "172.31.0.1", "127.0.0.1", "0:0:0:0:0:0:0:1", "fd00::5", "fe80::1%en0", "::ffff:10.0.0.1")
                .forEach { check(true, it) }
            // The last one is what Tailscale uses, which can be anywhere.
            listOf("203.0.113.5", "172.32.0.1", "2001:db8::1", "100.64.0.7", "localhost", "").forEach { check(false, it) }
        }

        test("a proxy at home doesn't bring others home") {
            check(false, "172.18.0.2", headersOf(forwardedFor, "203.0.113.5"))
            check(true, "172.18.0.2", headersOf(forwardedFor, "192.168.1.20"))
            // Whoever writes the header in front of the proxy.
            check(false, "172.18.0.2", headersOf(forwardedFor, "192.168.1.20, 203.0.113.5"))
            check(false, "203.0.113.5", headersOf(forwardedFor, "192.168.1.20"))
        }

        test("a proxy that doesn't tell who asks isn't at home") {
            check(false, "172.18.0.2", headersOf(HttpHeaders.XForwardedProto, "https"))
            check(false, "172.18.0.2", headersOf(forwardedFor, "unknown"))
            check(false, "127.0.0.1", headersOf("X-Real-IP", "203.0.113.5"))
            check(false, "127.0.0.1", headersOf(HttpHeaders.Forwarded, "for=203.0.113.5"))
            check(false, "127.0.0.1", headersOf(HttpHeaders.Via, "1.1 proxy"))
            check(false, "172.18.0.2", headersOf(forwardedFor, "192.168.1.20"), proxies("10.0.0.2"))
            check(true, "172.18.0.2", headersOf(), proxies("10.0.0.2"))
        }

        test("administrators choose what is home") {
            setNetworks("203.0.113.5, 2001:db8::/56")
            check(true, "203.0.113.5")
            check(true, "2001:db8:0:12::1")
            check(false, "2001:db8:0:100::1")
            check(false, "192.168.1.20")
            setNetworks("\"10.0.0.0/8\"")
            check(true, "10.0.0.1")
            // A part that can't be read doesn't change the others.
            setNetworks("nonsense, 10.0.0.0/8,")
            check(true, "10.0.0.1")
            check(false, "192.168.1.20")
            setNetworks("")
            check(false, "127.0.0.1")
        }
    })
