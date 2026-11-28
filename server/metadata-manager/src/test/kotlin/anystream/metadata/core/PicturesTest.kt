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
package anystream.metadata.core

import anystream.metadata.testing.testPicture
import io.kotest.assertions.withClue
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.util.zip.CRC32

class PicturesTest :
    FunSpec({
        fun webp(
            chunk: String,
            vararg content: Int,
        ): ByteArray {
            val data = chunk.encodeToByteArray() + byteArrayOf(32, 0, 0, 0) + ByteArray(32) { content.getOrElse(it) { 0 }.toByte() }
            return "RIFF".encodeToByteArray() + byteArrayOf((data.size + 4).toByte(), 0, 0, 0) + "WEBP".encodeToByteArray() + data
        }

        /** A small file that says it has a huge picture. */
        fun pngOfSize(
            width: Int,
            height: Int,
        ): ByteArray {
            val png = testPicture(format = "png")
            listOf(16 to width, 20 to height).forEach { (index, value) ->
                repeat(4) { png[index + it] = (value shr (24 - 8 * it)).toByte() }
            }
            val checksum = CRC32().apply { update(png, 12, 17) }.value
            repeat(4) { png[29 + it] = (checksum shr (24 - 8 * it)).toByte() }
            return png
        }

        test("pictures are known by their content") {
            listOf(
                "image/jpeg" to testPicture(format = "jpeg"),
                "image/png" to testPicture(format = "png"),
                "image/webp" to webp("VP8 ", 0, 0, 0, 0x9D, 1, 0x2A, 100, 0, 150, 0),
                "image/webp" to webp("VP8L", 0x2F, 99, 0x40, 0x25, 0),
                "image/webp" to webp("VP8X", 0, 0, 0, 0, 99, 0, 0, 149, 0, 0),
            ).forEach { (type, bytes) ->
                withClue(type) {
                    val picture = readPicture(bytes).shouldNotBeNull()
                    picture.mimeType shouldBe type
                    picture.width shouldBe 100
                    picture.height shouldBe 150
                    picture.bytes shouldBe bytes
                }
            }
        }

        test("anything else is refused") {
            val jpeg = testPicture(format = "jpeg")
            val png = testPicture(format = "png")
            listOf(
                "nothing" to byteArrayOf(),
                "text" to "poster.jpg".encodeToByteArray(),
                "a page" to "<html><script>alert(1)</script></html>".encodeToByteArray(),
                "SVG" to "<svg xmlns='http://www.w3.org/2000/svg'/>".encodeToByteArray(),
                "GIF" to testPicture(format = "gif"),
                "only the start of a JPEG" to jpeg.copyOf(3),
                "a page that starts like a JPEG" to jpeg.copyOf(3) + "<html>".encodeToByteArray(),
                "a part of a PNG" to png.copyOf(png.size / 2),
                "a PNG with a wrong start" to byteArrayOf(0) + png,
                "tiny" to testPicture(width = 1, height = 1),
                "huge" to pngOfSize(50_000, 50_000),
                "too many pixels" to pngOfSize(11_000, 11_000),
                "a negative size" to pngOfSize(-1, 100),
                "another RIFF file" to webp("VP8 ").also { "WAVE".encodeToByteArray().copyInto(it, 8) },
                "a cut WebP" to webp("VP8X", 0, 0, 0, 0, 99, 0, 0, 149, 0, 0).copyOf(40),
                "an unknown WebP" to webp("ABCD", 0, 0, 0, 0, 99, 0, 0, 149, 0, 0),
            ).forEach { (name, bytes) -> withClue(name) { readPicture(bytes).shouldBeNull() } }
        }
    })
