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
package anystream.metadata.testing

import java.awt.Color
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO

/** A picture of one [color], which makes its content. */
fun testPicture(
    color: Int = 0,
    format: String = "jpeg",
    width: Int = 100,
    height: Int = 150,
): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
    image.createGraphics().run {
        this.color = Color(color)
        fillRect(0, 0, width, height)
        dispose()
    }
    return ByteArrayOutputStream().also { check(ImageIO.write(image, format, it)) }.toByteArray()
}

/**
 * A transparent picture with letters of one color.
 *
 * @param share how much of it is covered by them.
 */
fun testLogo(
    color: Int,
    width: Int = 400,
    height: Int = 120,
    share: Double = 0.4,
): ByteArray {
    val image = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
    image.createGraphics().run {
        this.color = Color(color)
        fillRect(0, 0, (width * share).toInt(), height)
        dispose()
    }
    return ByteArrayOutputStream().also { check(ImageIO.write(image, "png", it)) }.toByteArray()
}
