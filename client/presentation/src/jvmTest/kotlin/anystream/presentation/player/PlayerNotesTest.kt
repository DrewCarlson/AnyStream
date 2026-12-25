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

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes

class PlayerNotesTest :
    FunSpec({
        test("the time that is left depends on the speed") {
            playingTimeLeft(10.minutes, 40.minutes) shouldBe 30.minutes
            playingTimeLeft(10.minutes, 40.minutes, speed = 1.5) shouldBe 20.minutes
        }

        test("nothing is told without a length or after the end") {
            playingTimeLeft(Duration.ZERO, Duration.ZERO) shouldBe null
            playingTimeLeft(10.minutes, Duration.INFINITE) shouldBe null
            playingTimeLeft(41.minutes, 40.minutes) shouldBe null
        }
    })
