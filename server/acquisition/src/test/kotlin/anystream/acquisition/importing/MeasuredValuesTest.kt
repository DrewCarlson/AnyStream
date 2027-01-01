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
package anystream.acquisition.importing

import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe

class MeasuredValuesTest :
    FunSpec({
        test("the bit depth is at the end of the pixel format") {
            val formats = mapOf(
                8 to listOf("yuv420p", "yuvj420p", "yuv410p", "nv12", "gray"),
                10 to listOf("yuv420p10le", "yuv422p10be", "p010le", "p010", "p210le", "gray10le"),
                12 to listOf("yuv444p12le", "p012le"),
                16 to listOf("yuv420p16le", "p016le"),
            )
            for ((depth, names) in formats) {
                for (name in names) {
                    withClue(name) { findBitDepth(name) shouldBe depth }
                }
            }
        }
    })
