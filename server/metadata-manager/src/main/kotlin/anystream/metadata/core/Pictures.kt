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

import anystream.metadata.core.api.ProviderImageBytes
import org.slf4j.LoggerFactory
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import javax.imageio.stream.MemoryCacheImageInputStream

private const val MIN_SIDE = 50
private const val MAX_SIDE = 12_000
private const val MAX_PIXELS = 40_000_000L

/** The longest side of what is decoded to see whether a picture is intact. */
private const val DECODED_SIDE = 256

private val JPEG_START = bytes(0xFF, 0xD8, 0xFF)
private val PNG_START = bytes(0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A, 0x1A, 0x0A)
private val WEBP_LOSSY_START = bytes(0x9D, 0x01, 0x2A)

private val logger = LoggerFactory.getLogger("anystream.metadata.core.Pictures")

/**
 * Null unless [bytes] are a JPEG, PNG or WebP picture of a usable size. Only the content counts, because the name and
 * type of a file can be anything.
 */
fun readPicture(bytes: ByteArray): ProviderImageBytes? {
    val (type, size) = when {
        bytes.hasAt(0, JPEG_START) -> "image/jpeg" to decode(bytes, "jpeg")
        bytes.hasAt(0, PNG_START) -> "image/png" to decode(bytes, "png")
        bytes.hasAt(0, "RIFF".encodeToByteArray()) -> "image/webp" to readWebpSize(bytes)?.takeIf { it.isUsable() }
        else -> return null
    }
    return size?.let { ProviderImageBytes(bytes, type, it.width, it.height) }
}

private class Size(
    val width: Int,
    val height: Int,
) {
    fun isUsable(): Boolean = minOf(width, height) >= MIN_SIDE && maxOf(width, height) <= MAX_SIDE && width.toLong() * height <= MAX_PIXELS
}

private fun decode(
    bytes: ByteArray,
    format: String,
): Size? {
    val reader = ImageIO.getImageReadersByFormatName(format).next()
    return try {
        reader.setInput(MemoryCacheImageInputStream(ByteArrayInputStream(bytes)), true, true)
        // Before decoding, a small file can contain a huge picture.
        val size = Size(reader.getWidth(0), reader.getHeight(0)).takeIf { it.isUsable() } ?: return null
        val step = (maxOf(size.width, size.height) / DECODED_SIDE).coerceAtLeast(1)
        val parameters = reader.defaultReadParam.apply { setSourceSubsampling(step, step, 0, 0) }
        // Java can't convert the colors of every JPEG, which isn't needed here.
        if (reader.canReadRaster()) reader.readRaster(0, parameters) else reader.read(0, parameters)
        size
    } catch (e: Exception) {
        // The readers fail in many ways with broken files.
        logger.debug("Not a {} picture", format, e)
        null
    } finally {
        reader.dispose()
    }
}

/** Java has no decoder for WebP, so this only reads what the file says about itself. */
private fun readWebpSize(bytes: ByteArray): Size? {
    if (bytes.size < 30 || !bytes.hasAt(8, "WEBP".encodeToByteArray())) return null
    if (bytes.readInt(4, 4).toUInt().toLong() + 8 > bytes.size) return null
    return when (bytes.decodeToString(12, 16)) {
        "VP8 " -> Size(bytes.readInt(26, 2) and 0x3FFF, bytes.readInt(28, 2) and 0x3FFF).takeIf { bytes.hasAt(23, WEBP_LOSSY_START) }
        "VP8L" -> bytes.readInt(21, 4).let { Size((it and 0x3FFF) + 1, (it shr 14 and 0x3FFF) + 1) }.takeIf { bytes[20] == 0x2F.toByte() }
        "VP8X" -> Size(bytes.readInt(24, 3) + 1, bytes.readInt(27, 3) + 1)
        else -> null
    }
}

private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

private fun ByteArray.hasAt(
    index: Int,
    expected: ByteArray,
): Boolean = size >= index + expected.size && expected.indices.all { this[index + it] == expected[it] }

private fun ByteArray.readInt(
    index: Int,
    length: Int,
): Int = (0 until length).fold(0) { value, offset -> value or ((this[index + offset].toInt() and 0xFF) shl (8 * offset)) }
