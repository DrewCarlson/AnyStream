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
package anystream.presentation.player

import anystream.models.rewindAfterBreak
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class RewindAfterBreakTest :
    FunSpec({
        test("a longer break goes back further, but never before the start") {
            val now = Instant.fromEpochSeconds(1_000_000)
            listOf(
                Triple(20.minutes, ZERO, 20.minutes),
                Triple(20.minutes, 10.minutes - 1.seconds, 20.minutes),
                Triple(20.minutes, 10.minutes, 20.minutes - 5.seconds),
                Triple(20.minutes, 23.hours, 20.minutes - 5.seconds),
                Triple(20.minutes, 1.days, 20.minutes - 10.seconds),
                Triple(4.seconds, 1.hours, ZERO),
                Triple(ZERO, 9.days, ZERO),
                // The clock of the server is ahead.
                Triple(20.minutes, -(1.hours), 20.minutes),
            ).forEach { (position, pause, expected) ->
                withClue("$position after $pause") { rewindAfterBreak(position, now - pause, now) shouldBe expected }
            }
        }
    })
