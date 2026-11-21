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

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.engine.spec.tempdir
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.shouldBe
import java.io.IOException
import java.nio.file.Path
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.readBytes
import kotlin.io.path.writeBytes
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

class BifFileWriterTest :
    FunSpec({
        val dir = tempdir().toPath()

        fun createFrames(vararg sizes: Int): List<Path> =
            sizes.mapIndexed { index, size ->
                dir.resolve("frame-$index").apply { writeBytes(Random(index).nextBytes(size)) }
            }

        test("images of all sizes can be read again, with their interval") {
            val target = dir.resolve("index.bif")
            val frames = createFrames(500, 30_000, 1, 8_192, 100_000)
            writeBifFile(target, frames, 10.seconds)

            BifFileReader.open("$target").use { file ->
                file.header.imageCount shouldBe 5
                file.header.frameIntervalMs shouldBe 10_000
                frames.forEachIndexed { index, frame ->
                    val read = file.readFrame(index)
                    read.timestampMs shouldBe index * 10_000
                    read.bytes.toList() shouldBe frame.readBytes().toList()
                }
            }
            BifFileReader.open("$target").use { file ->
                file.readFrames().map { it.toList() } shouldBe frames.map { it.readBytes().toList() }
            }
        }

        test("a file without images is valid") {
            val target = dir.resolve("empty.bif")
            writeBifFile(target, emptyList(), 2.seconds)
            BifFileReader.open("$target").use { it.readFrames().shouldBeEmpty() }
        }

        test("a failure keeps the existing file and leaves nothing behind") {
            val target = dir.resolve("kept").toFile().run {
                mkdir()
                toPath().resolve("index.bif")
            }
            target.writeBytes(byteArrayOf(1))
            shouldThrow<IOException> { writeBifFile(target, createFrames(10) + dir.resolve("missing"), 2.seconds) }
            target.readBytes().toList() shouldBe listOf<Byte>(1)
            target.parent
                .listDirectoryEntries()
                .map { it.name }
                .shouldContainExactly("index.bif")
        }
    })
