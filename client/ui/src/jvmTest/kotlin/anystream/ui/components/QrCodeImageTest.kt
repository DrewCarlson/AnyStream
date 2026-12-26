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
package anystream.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.remember
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.use
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import java.io.File
import javax.imageio.ImageIO

private const val PAIRING = "8c1f8c1e-54f0-4c2c-9b53-2b8c0a5f7f10"
private const val NEARBY =
    "anystream-pair:1:0123456789abcdef012345:0123456789abcdef01234-:50144:192.168.100.107,192.168.200.108,172.16.100.101,10.100.100.100"

private fun draw(
    content: String,
    hasEmblem: Boolean,
    size: Int,
): ImageBitmap =
    ImageComposeScene(size, size, Density(1f)) {
        val drawing = remember { createQrCodeDrawing(content, hasEmblem).shouldNotBeNull() }
        Canvas(Modifier.fillMaxSize().background(Color.White).padding((size / 14).dp)) { draw(drawing) }
    }.use { it.render().toComposeImageBitmap() }

private fun read(image: ImageBitmap): String {
    val pixels = IntArray(image.width * image.height)
    image.readPixels(pixels)
    val source = RGBLuminanceSource(image.width, image.height, pixels)
    return QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text
}

class QrCodeImageTest :
    FunSpec({
        // To look at them.
        val folder = System.getenv("QR_CODES")?.let(::File)

        mapOf("pairing" to PAIRING, "nearby" to NEARBY, "short" to NEARBY.substringBefore(',')).forEach { (name, content) ->
            test("the $name code can be read with the emblem") {
                listOf(240, 333, 600).forEach { size ->
                    val image = draw(content, hasEmblem = true, size = size)
                    if (folder != null) ImageIO.write(image.toAwtImage(), "png", folder.resolve("$name-$size.png"))
                    read(image) shouldBe content
                }
            }
        }

        test("a code for other apps has no emblem") {
            val url = "otpauth://totp/AnyStream:user?secret=JBSWY3DPEHPK3PXP&issuer=AnyStream"
            read(draw(url, hasEmblem = false, size = 220)) shouldBe url
        }
    })
