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

import anystream.data.UserLogin
import anystream.db.createUserObject
import anystream.models.SessionId
import anystream.models.api.PairingDevice
import anystream.models.api.PairingMessage
import anystream.util.ClientAddress
import anystream.util.ClientDevice
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class PairingCodesTest :
    FunSpec({
        val approval = PairingApproval(UserLogin(createUserObject(), emptySet()), SessionId("session"))

        test("a waiting code expires") {
            val time = TestTimeSource()
            val codes = PairingCodes(time)
            val code = codes.start()

            time += 59.seconds
            codes[code] shouldBe PairingMessage.Idle
            time += 2.seconds
            codes[code] shouldBe null
        }

        test("an authorized code can be used for another 60 seconds") {
            val time = TestTimeSource()
            val codes = PairingCodes(time)
            val used = codes.start()
            val unused = codes.start()

            time += 59.seconds
            codes.authorize(used, approval)
            codes.authorize(unused, approval)
            val usedSecret = codes.secret(used)
            val unusedSecret = codes.secret(unused)
            time += 59.seconds
            codes.redeem(used, usedSecret) shouldBe approval
            codes.redeem(used, usedSecret) shouldBe null
            time += 2.seconds
            codes.redeem(unused, unusedSecret) shouldBe null
        }

        test("a wrong secret uses the code up") {
            val codes = PairingCodes()
            val code = codes.start()
            codes.redeem(code, "") shouldBe null
            codes.authorize(code, approval) shouldBe false
            codes[code] shouldBe null
        }

        test("a wrong secret uses an approved code up") {
            val codes = PairingCodes()
            val code = codes.start()
            codes.authorize(code, approval) shouldBe true
            val secret = codes.secret(code)

            codes.redeem(code, "wrong") shouldBe null
            codes.redeem(code, secret) shouldBe null
        }

        test("the first question about a device gives more time, others don't") {
            val time = TestTimeSource()
            val codes = PairingCodes(time)
            val code = codes.start(ClientDevice("Living Room TV", "Android TV"), home)
            codes.isScanned(code) shouldBe false

            time += 59.seconds
            codes.scan(code, home) shouldBe PairingDevice("Living Room TV", "Android TV")
            codes.isScanned(code) shouldBe true
            time += 119.seconds
            codes.scan(code, home) shouldBe PairingDevice("Living Room TV", "Android TV")
            time += 2.seconds
            codes.scan(code, home) shouldBe null
            codes.authorize(code, approval) shouldBe false
        }

        test("only the first decision counts") {
            val codes = PairingCodes()
            val declined = codes.start()
            codes.decline(declined) shouldBe true
            codes.authorize(declined, approval) shouldBe false
            codes.scan(declined, home) shouldBe null
            codes[declined] shouldBe PairingMessage.Declined

            val approved = codes.start()
            codes.authorize(approved, approval) shouldBe true
            val secret = codes.secret(approved)
            codes.decline(approved) shouldBe false
            codes.authorize(approved, approval) shouldBe false
            codes.redeem(approved, secret) shouldBe approval
        }

        test("a device is only elsewhere when that is certain") {
            fun areElsewhere(
                first: String,
                second: String,
            ) = areInOtherNetworks(ClientAddress(first), ClientAddress(second)).also {
                areInOtherNetworks(ClientAddress(second), ClientAddress(first)) shouldBe it
            }
            listOf(
                "192.168.1.5" to "192.168.1.6",
                "192.168.1.5" to "10.0.0.6",
                "203.0.113.5" to "203.0.113.5",
                // One of them can use IPv6 at the same place.
                "203.0.113.5" to "2001:db8::1",
                "2001:db8:0:1::1" to "2001:db8:0:1::2",
                "fd00::1" to "2001:db8::1",
                // Containers, VPNs and the computer itself.
                "172.17.0.1" to "203.0.113.5",
                "100.64.0.1" to "203.0.113.5",
                "127.0.0.1" to "203.0.113.5",
                "unknown" to "203.0.113.5",
            ).forEach { (first, second) -> withClue("$first and $second") { areElsewhere(first, second) shouldBe false } }
            listOf(
                "203.0.113.5" to "198.51.100.7",
                "192.168.1.5" to "203.0.113.5",
                "2001:db8:0:1::1" to "2001:db8:0:2::1",
            ).forEach { (first, second) -> withClue("$first and $second") { areElsewhere(first, second) shouldBe true } }
            areInOtherNetworks(ClientAddress("203.0.113.5", isProxy = true), ClientAddress("198.51.100.7")) shouldBe false
        }
    })

private val home = ClientAddress("192.168.1.5")

private fun PairingCodes.secret(code: String): String = get(code).shouldBeInstanceOf<PairingMessage.Authorized>().secret
