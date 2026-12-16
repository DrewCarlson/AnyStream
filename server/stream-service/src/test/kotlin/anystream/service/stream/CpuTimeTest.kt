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
package anystream.service.stream

import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class CpuTimeTest :
    FunSpec({
        test("the time of a process that works grows").config(enabled = !IS_WINDOWS) {
            val process = ProcessBuilder("yes").redirectOutput(ProcessBuilder.Redirect.DISCARD).start()
            try {
                eventually(10.seconds) { process.readCpuTime().shouldNotBeNull() shouldBeGreaterThan 100.milliseconds }
            } finally {
                process.destroyForcibly()
            }
        }

        test("what ps writes is read in all languages") {
            parseCpuTime("   0:01.25\n") shouldBe 1250.milliseconds
            parseCpuTime("125:02,50\n") shouldBe 125.minutes + 2500.milliseconds
            parseCpuTime("").shouldBeNull()
            parseCpuTime("-").shouldBeNull()
        }
    })
