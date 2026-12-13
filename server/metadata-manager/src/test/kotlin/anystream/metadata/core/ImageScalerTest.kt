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

import anystream.db.bindFileSystem
import anystream.metadata.testing.testPicture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.shouldBe
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.io.path.createDirectories
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.inputStream
import kotlin.io.path.listDirectoryEntries
import kotlin.io.path.name
import kotlin.io.path.writeBytes

class ImageScalerTest :
    FunSpec({
        val fs by bindFileSystem()
        val scaler = ImageScaler()

        fun save(
            name: String,
            bytes: ByteArray,
        ): Path =
            fs.getPath("/pictures/$name").apply {
                parent.createDirectories()
                writeBytes(bytes)
            }

        fun Path.read(): BufferedImage = inputStream().use { ImageIO.read(it) }

        test("a picture gets the next fixed width once, and is never enlarged") {
            val picture = save("a.jpg", testPicture(width = 1000, height = 1500))
            val scaled = scaler.scale(picture, 200)
            scaled.name shouldBe "a-300.jpg"
            scaled.read().run { width to height } shouldBe (300 to 450)
            val time = scaled.getLastModifiedTime()
            scaler.scale(picture, 300) shouldBe scaled
            scaled.getLastModifiedTime() shouldBe time
            scaler.scale(picture, 1).name shouldBe "a-180.jpg"
            listOf(0, -1, 1000, 1280, 1920).forEach { scaler.scale(picture, it) shouldBe picture }
            picture.parent.listDirectoryEntries().map { it.name } shouldContainExactlyInAnyOrder listOf("a.jpg", "a-180.jpg", "a-300.jpg")

            deleteScaled(picture)
            picture.parent.listDirectoryEntries() shouldBe listOf(picture)
        }

        test("logos stay transparent") {
            val image = BufferedImage(800, 200, BufferedImage.TYPE_INT_ARGB)
            val bytes = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
            val scaled = scaler.scale(save("logo.png", bytes), 300)
            scaled.name shouldBe "logo-300.png"
            scaled.read().run {
                width to height shouldBe (300 to 75)
                getRGB(10, 10) ushr 24 shouldBe 0
            }
        }

        test("what can't be read is sent as it is") {
            listOf("broken.jpg", "unknown.bin", "animated.gif").forEach { name ->
                val picture = save(name, byteArrayOf(1, 2, 3))
                scaler.scale(picture, 300) shouldBe picture
            }
        }
    })
