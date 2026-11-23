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
import anystream.models.api.PairingMessage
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
            codes.authorize(code, approval)
            val secret = codes.secret(code)

            codes.redeem(code, "wrong") shouldBe null
            codes.redeem(code, secret) shouldBe null
        }
    })

private fun PairingCodes.secret(code: String): String = get(code).shouldBeInstanceOf<PairingMessage.Authorized>().secret
