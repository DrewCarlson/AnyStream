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
package anystream.books.mobi

import java.util.zip.DataFormatException
import java.util.zip.Inflater

private const val START_BYTES = 12
private const val MAX_FONT_BYTES = 16 * 1024 * 1024
private const val FONT_IS_PACKED = 1
private const val FONT_IS_MIXED = 2
private const val MIXED_FONT_BYTES = 1_040

/** The pictures and fonts in some of the records, which have their numbers from 1. */
internal class MobiResources(
    private val records: PalmDatabase,
    ranges: List<IntRange>,
) {
    private val numbers = ranges.flatten()

    /** Null for the records in between that are something else. */
    private val names: List<String?> = numbers.mapIndexed { index, record ->
        findType(records.readStart(record, START_BYTES))?.let { "${(index + 1).toString().padStart(5, '0')}.$it" }
    }

    val all: List<String> get() = names.filterNotNull()

    fun nameOf(number: Int): String? = names.getOrNull(number - 1)

    /** Null when it is damaged. */
    fun read(name: String): ByteArray? {
        val bytes = records.read(numbers[name.substringBefore('.').toInt() - 1])
        return if (bytes.text(0, 4) == "FONT") readFont(bytes) else bytes
    }

    private fun findType(start: ByteArray): String? {
        val text = start.text(0, start.size)
        return when {
            text.startsWith("\u00FF\u00D8\u00FF") -> "jpg"
            text.startsWith("\u0089PNG") -> "png"
            text.startsWith("GIF8") -> "gif"
            text.startsWith("RIFF") && text.endsWith("WEBP") -> "webp"
            text.startsWith("FONT") -> "ttf"
            else -> null
        }
    }
}

private fun readFont(record: ByteArray): ByteArray? {
    if (record.size < 24) return null
    val size = record.u32(4)
    val flags = record.u32(8)
    val start = record.u32(12)
    val keyLength = record.u32(16)
    val keyStart = record.u32(20)
    if (size !in 0..MAX_FONT_BYTES || start !in 24..record.size) return null
    val font = record.copyOfRange(start, record.size)
    if (flags and FONT_IS_MIXED != 0 && keyLength > 0) {
        if (keyStart < 0 || keyLength > record.size - keyStart) return null
        for (index in 0 until minOf(font.size, MIXED_FONT_BYTES)) {
            font[index] = (font.u8(index) xor record.u8(keyStart + index % keyLength)).toByte()
        }
    }
    if (flags and FONT_IS_PACKED == 0) return font
    val inflater = Inflater()
    return try {
        inflater.setInput(font)
        val unpacked = ByteArray(size)
        unpacked.takeIf { inflater.inflate(it) == size }
    } catch (_: DataFormatException) {
        null
    } finally {
        inflater.end()
    }
}
