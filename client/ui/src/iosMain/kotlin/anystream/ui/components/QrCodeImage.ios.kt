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

import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import org.jetbrains.skia.Image
import org.jetbrains.skia.makeFromEncoded
import platform.CoreImage.CIContext
import platform.CoreImage.CIFilter
import platform.CoreImage.QRCodeGenerator
import platform.CoreImage.createCGImage
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Foundation.setValue
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation

@OptIn(BetaInteropApi::class)
internal actual fun createQrMatrix(
    content: String,
    isRobust: Boolean,
): List<BooleanArray>? {
    val bytes = content.encodeToByteArray()
    val message = bytes.usePinned { NSData.create(bytes = it.addressOf(0), length = bytes.size.toULong()) }
    val image = CIFilter
        .QRCodeGenerator()
        .apply {
            setValue(message, forKey = "inputMessage")
            setValue(if (isRobust) "Q" else "L", forKey = "inputCorrectionLevel")
        }.outputImage ?: return null
    val png = UIImagePNGRepresentation(UIImage.imageWithCGImage(CIContext().createCGImage(image, image.extent))) ?: return null
    // Each block is one pixel.
    val pixels = Image.makeFromEncoded(png).toComposeImageBitmap().toPixelMap()

    fun isDark(
        x: Int,
        y: Int,
    ) = pixels[x, y].luminance() < 0.5f
    val margin = (0 until pixels.width).firstOrNull { isDark(it, it) } ?: return null
    val size = pixels.width - 2 * margin
    return List(size) { y -> BooleanArray(size) { x -> isDark(margin + x, margin + y) } }
}
