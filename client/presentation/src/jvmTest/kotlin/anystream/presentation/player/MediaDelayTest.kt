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
package anystream.presentation.player

import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class MediaDelayTest :
    FunSpec({
        test("delays are told in tenths of a second") {
            ZERO.delayLabel shouldBe "As in the file"
            300.milliseconds.delayLabel shouldBe "0.3 s later"
            (-100).milliseconds.delayLabel shouldBe "0.1 s earlier"
            (-12.5).seconds.delayLabel shouldBe "12.5 s earlier"
            10.seconds.delayLabel shouldBe "10 s later"
            DELAY_STEPS.map { it.delayStepLabel } shouldBe listOf("−1 s", "−0.1 s", "+0.1 s", "+1 s")
        }
    })
