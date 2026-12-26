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
package anystream.libs

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import anystream.presentation.core.QrCodeShapes
import org.jetbrains.compose.web.dom.Div
import kotlin.js.json

// https://www.npmjs.com/package/qrcode#createtext-options
@JsModule("qrcode")
@JsNonModule
private external object QRCode {
    fun create(
        text: String,
        options: dynamic,
    ): dynamic
}

/** @param hasEmblem shows the play icon of the logo in the center, for codes that are scanned with the app. */
@Composable
fun QRCodeImage(
    text: String,
    label: String,
    className: String,
    hasEmblem: Boolean = false,
) {
    val shapes = remember(text, hasEmblem) {
        val modules = QRCode.create(text, json("errorCorrectionLevel" to if (hasEmblem) "Q" else "M")).modules
        val size = modules.size as Int
        QrCodeShapes(size, hasEmblem) { x, y -> modules.data[y * size + x] == 1 }
    }
    Div({
        classes(className)
        attr("role", "img")
        attr("aria-label", label)
    }) {
        DisposableEffect(shapes) {
            scopeElement.innerHTML = shapes.toSvg()
            onDispose { scopeElement.innerHTML = "" }
        }
    }
}

/** Contains nothing but numbers from the code. */
private fun QrCodeShapes.toSvg(): String {
    val ink = color(QrCodeShapes.INK)
    val accent = color(QrCodeShapes.ACCENT)
    val middle = size / 2.0
    val emblem = if (emblemRadius == 0.0) {
        ""
    } else {
        """<circle cx="$middle" cy="$middle" r="$emblemRadius" fill="$accent"/>""" +
            """<path transform="translate($middle $middle) scale(${emblemRadius / QrCodeShapes.LOGO_RADIUS})" """ +
            """d="$emblemTriangle" fill="#fff"/>"""
    }
    return """<svg viewBox="0 0 $size $size" aria-hidden="true"><path d="$blocks" fill="$ink"/>""" +
        """<path d="$accents" fill="$accent"/>$emblem</svg>"""
}

private fun color(argb: Long): String = "#" + (argb and 0xFFFFFF).toString(16).padStart(6, '0')
