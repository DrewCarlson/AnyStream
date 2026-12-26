/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import androidx.compose.ui.geometry.Rect
import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

private const val SIZE = 200

class QrScannerTest {
    private val code = QRCodeWriter().encode("pairing-code", BarcodeFormat.QR_CODE, SIZE, SIZE)

    /** Without the room after the last row, like the images of a camera. */
    private fun image(rowStride: Int) =
        ByteArray(rowStride * (SIZE - 1) + SIZE) { index ->
            val x = index % rowStride
            if (x < SIZE && code[x, index / rowStride]) 0 else -1
        }

    @Test
    fun `a code is found with and without room between the rows`() {
        listOf(SIZE, SIZE + 56).forEach { rowStride ->
            assertEquals("pairing-code", QRCodeReader().decode(image(rowStride), rowStride, SIZE, SIZE))
        }
    }

    @Test
    fun `a picture without a code is nothing`() {
        assertNull(QRCodeReader().decode(ByteArray(SIZE * SIZE), SIZE, SIZE, SIZE))
    }

    @Test
    fun `a code that can't be read is found by its corners`() {
        val luminance = image(SIZE)
        // Without most of its content.
        for (y in 85 until SIZE) luminance.fill(-1, y * SIZE + 85, (y + 1) * SIZE)
        val found = mutableListOf<Rect>()
        assertNull(QRCodeReader().decode(luminance, SIZE, SIZE, SIZE) { found += it })
        val bounds = found.single()
        listOf(bounds.left, bounds.top).forEach { assertEquals(0.185f, it, 0.03f) }
        listOf(bounds.right, bounds.bottom).forEach { assertEquals(0.815f, it, 0.03f) }
    }

    @Test
    fun `only what can't be read is reported`() {
        val found = mutableListOf<Rect>()
        QRCodeReader().decode(image(SIZE), SIZE, SIZE, SIZE) { found += it }
        QRCodeReader().decode(ByteArray(SIZE * SIZE), SIZE, SIZE, SIZE) { found += it }
        assertEquals(emptyList<Rect>(), found)
    }
}
