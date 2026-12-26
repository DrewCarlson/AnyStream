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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import anystream.presentation.core.QrCodeShapes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** @param hasEmblem shows the play icon of the logo in the center, for codes that are scanned with the app. */
@Composable
fun QrCodeImage(
    content: String,
    contentDescription: String,
    modifier: Modifier = Modifier,
    hasEmblem: Boolean = false,
) {
    val drawing by produceState<QrCodeDrawing?>(null, content, hasEmblem) {
        value = withContext(Dispatchers.Default) { createQrCodeDrawing(content, hasEmblem) }
    }
    Box(
        modifier = modifier.aspectRatio(1f).background(Color.White),
        contentAlignment = Alignment.Center,
    ) {
        when (val current = drawing) {
            null -> CircularProgressIndicator()
            else -> Canvas(Modifier.fillMaxSize().semantics { this.contentDescription = contentDescription }) { draw(current) }
        }
    }
}

internal class QrCodeDrawing(
    val shapes: QrCodeShapes,
) {
    val blocks: Path = parse(shapes.blocks)
    val accents: Path = parse(shapes.accents)
    val triangle: Path = parse(shapes.emblemTriangle)
}

internal fun createQrCodeDrawing(
    content: String,
    hasEmblem: Boolean,
): QrCodeDrawing? {
    val matrix = createQrMatrix(content, isRobust = hasEmblem) ?: return null
    return QrCodeDrawing(QrCodeShapes(matrix.size, hasEmblem) { x, y -> matrix[y][x] })
}

internal fun DrawScope.draw(drawing: QrCodeDrawing) {
    val shapes = drawing.shapes
    val blockSize = size.minDimension / shapes.size
    val accent = Color(QrCodeShapes.ACCENT)
    withTransform({ scale(blockSize, blockSize, Offset.Zero) }) {
        drawPath(drawing.blocks, Color(QrCodeShapes.INK))
        drawPath(drawing.accents, accent)
    }
    if (shapes.emblemRadius == 0.0) return
    val radius = shapes.emblemRadius.toFloat() * blockSize
    val logoScale = radius / QrCodeShapes.LOGO_RADIUS.toFloat()
    drawCircle(accent, radius)
    withTransform({
        translate(center.x, center.y)
        scale(logoScale, logoScale, Offset.Zero)
    }) {
        drawPath(drawing.triangle, Color.White)
    }
}

private fun parse(path: String): Path = PathParser().parsePathString(path).toPath()

/**
 * The rows of a QR code without the space around it, true is dark. Null when [content] doesn't fit.
 *
 * @param isRobust whether it can still be read when a part is covered.
 */
internal expect fun createQrMatrix(
    content: String,
    isRobust: Boolean,
): List<BooleanArray>?
