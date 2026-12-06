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
package anystream.service.user

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Instant

/** The secret of the RFCs, "12345678901234567890". */
private const val RFC_SECRET = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ"

class OneTimeCodesTest :
    FunSpec({
        val key = decodeBase32(RFC_SECRET)

        test("base32 is decoded like in RFC 4648") {
            key.decodeToString() shouldBe "12345678901234567890"
            listOf("MY" to "f", "MZXQ" to "fo", "MZXW6" to "foo", "MZXW6YQ" to "foob", "MZXW6YTB" to "fooba", "MZXW6YTBOI" to "foobar")
                .forEach { (text, decoded) -> decodeBase32(text).decodeToString() shouldBe decoded }
        }

        test("the codes of RFC 4226") {
            List(10) { oneTimeCode(key, it.toLong()) } shouldBe
                listOf("755224", "287082", "359152", "969429", "338314", "254676", "287922", "162583", "399871", "520489")
        }

        test("the codes of RFC 6238, which has two more digits in front") {
            mapOf(
                59L to "94287082",
                1111111109L to "07081804",
                1111111111L to "14050471",
                1234567890L to "89005924",
                2000000000L to "69279037",
                20000000000L to "65353130",
            ).forEach { (seconds, code) ->
                oneTimeCode(key, timeStep(Instant.fromEpochSeconds(seconds))) shouldBe code.takeLast(6)
            }
        }

        test("clocks can differ by one step") {
            val time = Instant.fromEpochSeconds(1234567890)
            val step = timeStep(time)

            (-2..2L).map { findTimeStep(RFC_SECRET, oneTimeCode(key, step + it), time) } shouldBe
                listOf(null, step - 1, step, step + 1, null)
        }

        test("only six digits are a code") {
            listOf("000000", "123456").all(::isOneTimeCode) shouldBe true
            listOf("", "12345", "1234567", "12345A", "\u0661\u0662\u0663\u0664\u0665\u0666").none(::isOneTimeCode) shouldBe true
        }
    })
