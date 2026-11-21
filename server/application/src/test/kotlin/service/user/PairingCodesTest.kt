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

import anystream.models.UserId
import anystream.models.api.PairingMessage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

class PairingCodesTest :
    FunSpec({
        test("a waiting code expires") {
            val time = TestTimeSource()
            val codes = PairingCodes(time)
            val code = codes.start()

            time += 59.seconds
            codes[code] shouldBe PairingMessage.Idle
            time += 2.seconds
            codes[code] shouldBe null
            codes.remove(code) shouldBe null
        }

        test("an authorized code can be used for another 60 seconds") {
            val time = TestTimeSource()
            val codes = PairingCodes(time)
            val used = codes.start()
            val unused = codes.start()

            time += 59.seconds
            codes.authorize(used, UserId("user"))
            codes.authorize(unused, UserId("user"))
            time += 59.seconds
            codes.remove(used).shouldBeInstanceOf<PairingMessage.Authorized>().userId shouldBe "user"
            time += 2.seconds
            codes.remove(unused) shouldBe null
        }
    })
