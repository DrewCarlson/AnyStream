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
package anystream.util

import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class BifFrameTest :
    FunSpec({
        val dir = tempdir().toPath()
        val file = dir.resolve("index.bif")
        writeBifFile(
            file,
            listOf("first", "2nd", "last one").map { text -> dir.resolve(text).apply { writeText(text) } },
            interval = 10.seconds,
        )

        test("the picture of a scene is never from before its start") {
            mapOf(
                (-5).seconds to "first",
                0.seconds to "first",
                1.milliseconds to "2nd",
                10.seconds to "2nd",
                11.seconds to "last one",
                99.hours to "last one",
            ).forEach { (position, text) -> readBifFrame(file, position)?.decodeToString() shouldBe text }
        }

        test("a file that is incomplete or empty has no pictures") {
            val broken = dir.resolve("broken.bif")
            listOf(0, 1, 64, 70, file.readBytes().size - 1).forEach { size ->
                broken.writeBytes(file.readBytes().copyOf(size))
                readBifFrame(broken, 30.seconds).shouldBeNull()
            }
            writeBifFile(broken, emptyList(), 10.seconds)
            readBifFrame(broken, 0.seconds).shouldBeNull()
        }
    })
