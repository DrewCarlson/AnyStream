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
package anystream.service.user

import anystream.config.AnyStreamConfig
import anystream.models.UserId
import anystream.util.ClientAddress
import anystream.util.TrustedProxies
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class LoginThrottleTest :
    FunSpec({
        val time = TestTimeSource()

        fun proxies(vararg networks: String) = TrustedProxies(AnyStreamConfig(network = AnyStreamConfig.NetworkConfig(networks.toList())))

        fun LoginThrottle.startTimes(
            times: Int,
            username: String = "user",
            address: String = "10.0.0.1",
        ) = List(times) { start(username, ClientAddress(address)) }.count { it == null }

        test("a user gets one more attempt every minute") {
            val throttle = LoginThrottle(time, 100)

            throttle.startTimes(20) shouldBe 10
            throttle.start("user", ClientAddress("10.0.0.1")) shouldBe 1.minutes
            time += 59.seconds
            throttle.startTimes(5) shouldBe 0
            time += 1.seconds
            throttle.startTimes(5) shouldBe 1
            time += 1.minutes * 30
            throttle.startTimes(20) shouldBe 10
        }

        test("the holder of an invite can't try many usernames, while many can join with it") {
            val throttle = LoginThrottle(time, 1000)
            val shared = ClientAddress("172.17.0.1", isShared = true)
            repeat(200) {
                throttle.startSignup("family", ClientAddress("203.0.113.5")) shouldBe null
                throttle.succeedSignup("family", ClientAddress("203.0.113.5"))
            }

            // Another invite doesn't help.
            List(200) { throttle.startSignup("invite${it % 2}", ClientAddress("203.0.113.5")) }.count { it == null } shouldBe 50
            throttle.startSignup("family", ClientAddress("203.0.113.6")) shouldBe null
            // Behind a proxy that hides who it is, only those with the same invite are kept out.
            List(200) { throttle.startSignup("family", shared) }.count { it == null } shouldBe 50
            throttle.startSignup("friends", shared) shouldBe null
            throttle.start("user", ClientAddress("203.0.113.5")) shouldBe null
        }

        test("others are not affected") {
            val throttle = LoginThrottle(time, 100)
            throttle.startTimes(20)

            throttle.start("user", ClientAddress("10.0.0.2")) shouldBe null
            throttle.start("other", ClientAddress("10.0.0.1")) shouldBe null
        }

        test("one public address can't try many users") {
            val throttle = LoginThrottle(time, 1000)

            List(200) { throttle.start("user$it", ClientAddress("203.0.113.5")) }.count { it == null } shouldBe 50
            throttle.start("user", ClientAddress("203.0.113.6")) shouldBe null
        }

        test("the right password gives the attempts back, but not those for other users") {
            val throttle = LoginThrottle(time, 1000)
            val address = ClientAddress("203.0.113.5")
            repeat(100) {
                throttle.start("user", address) shouldBe null
                throttle.succeed("user", address)
            }

            List(200) {
                // Their own account doesn't help someone to guess the passwords of others.
                if (throttle.start("user", address) == null) throttle.succeed("user", address)
                throttle.start("other$it", address)
            }.count { it == null } shouldBe 50
        }

        test("addresses of one IPv6 network count together") {
            val throttle = LoginThrottle(time, 100)

            List(20) { throttle.start("user", ClientAddress("2001:db8:0:1:0:0:0:$it")) }.count { it == null } shouldBe 10
            throttle.start("user", ClientAddress("2001:db8:0:2:0:0:0:1")) shouldBe null
        }

        listOf(
            "a computer at home" to { i: Int -> "192.168.1.66" to listOf("8.8.${i / 250}.${i % 250}") },
            "a client in front of a proxy" to { i: Int -> "172.18.0.2" to listOf("8.8.${i / 250}.${i % 250}, 192.168.1.66") },
        ).forEach { (name, request) ->
            test("invented addresses don't give more attempts to $name") {
                val throttle = LoginThrottle(time, 1000)
                val proxies = TrustedProxies(AnyStreamConfig())
                val clients = List(200) { i -> request(i).let { (peer, header) -> proxies.clientAddress(peer, header) } }

                clients.count { throttle.start("user", it) == null } shouldBe 50
                time += 20.seconds
                clients.count { throttle.start("user", it) == null } shouldBe 1
                throttle.start("other", clients.first()) shouldBe null
            }
        }

        test("one client of a proxy doesn't use up the attempts of the others") {
            val throttle = LoginThrottle(time, 1000)
            val attacker = ClientAddress("203.0.113.5", forwardedBy = "172.18.0.2")
            val other = ClientAddress("203.0.113.6", forwardedBy = "172.18.0.2")

            List(200) { throttle.start("user", attacker) }.count { it == null } shouldBe 10
            repeat(100) {
                throttle.start("user", other) shouldBe null
                throttle.succeed("user", other)
            }
        }

        test("someone who invents the address of a user doesn't use up their attempts") {
            val throttle = LoginThrottle(time, 1000)
            repeat(20) { throttle.start("user", ClientAddress("203.0.113.5", forwardedBy = "192.168.1.66")) }

            throttle.start("user", ClientAddress("203.0.113.5", forwardedBy = "172.18.0.2")) shouldBe null
        }

        listOf(
            "an unconfigured proxy" to TrustedProxies(AnyStreamConfig()).clientAddress("172.18.0.2", emptyList()),
            "a public proxy" to proxies("203.0.113.9").clientAddress("203.0.113.9", emptyList()),
            "Docker" to proxies("127.0.0.1").clientAddress("172.17.0.1", emptyList()),
            "Docker with IPv6" to proxies("127.0.0.1").clientAddress("fd00:0:0:0:0:0:0:1", emptyList()),
            "a tunnel on the same computer" to proxies("10.0.0.2").clientAddress("127.0.0.1", emptyList()),
        ).forEach { (name, shared) ->
            test("unknown users don't keep others out who share the address of $name") {
                val throttle = LoginThrottle(time, 1000)
                repeat(200) { throttle.start("unknown$it", shared) }

                List(20) { throttle.start("user", shared) }.count { it == null } shouldBe 10
            }
        }

        test("nobody can keep a user out from other addresses behind a proxy that is listed") {
            val throttle = LoginThrottle(time, 1000)
            val listed = proxies("172.18.0.2")
            val attempts = List(100) { listed.clientAddress("172.18.0.2", listOf("2001:db8:0:${it / 20}::1")) }

            attempts.count { throttle.start("user", it) == null } shouldBe 50

            throttle.start("user", listed.clientAddress("172.18.0.2", listOf("203.0.113.6"))) shouldBe null
        }

        test("a computer in the IPv6 network of a proxy doesn't use up the attempts of its visitors") {
            val throttle = LoginThrottle(time, 1000)
            val proxies = TrustedProxies(AnyStreamConfig())
            repeat(20) { throttle.start("user", proxies.clientAddress("fd00::66", listOf("203.0.113.6"))) }
            repeat(200) { throttle.start("user", proxies.clientAddress("fd00::66", listOf("8.8.8.$it"))) }

            throttle.start("user", proxies.clientAddress("fd00::10", listOf("203.0.113.6"))) shouldBe null
        }

        test("changing the password only counts for the user") {
            val throttle = LoginThrottle(time, 1000)
            val user = UserId("id")
            throttle.startTimes(200)

            repeat(20) {
                throttle.startPasswordChange(user) shouldBe null
                throttle.succeedPasswordChange(user)
            }
            List(20) { throttle.startPasswordChange(user) }.count { it == null } shouldBe 10
            throttle.startPasswordChange(UserId("other")) shouldBe null
        }

        test("codes, PINs and passwords are counted separately") {
            val throttle = LoginThrottle(time, 1000)
            val user = UserId("id")

            List(20) { throttle.startCode(user) }.count { it == null } shouldBe 10
            throttle.startPin(user) shouldBe null
            throttle.startPasswordChange(user) shouldBe null
            throttle.startCode(UserId("other")) shouldBe null
            throttle.succeedCode(user)
            throttle.startCode(user) shouldBe null
        }

        test("many addresses don't make it forget who tried the most") {
            val throttle = LoginThrottle(time, 100)
            throttle.startTimes(20)

            repeat(5_000) { throttle.start("user", ClientAddress("10.1.${it / 250}.${it % 250}")) }

            throttle.start("user", ClientAddress("10.0.0.1")).shouldNotBeNull()
        }
    })
