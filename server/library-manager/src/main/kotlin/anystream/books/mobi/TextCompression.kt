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

import java.io.ByteArrayOutputStream

/** Short copies of the last 2047 bytes, and a space with a letter in one byte. */
internal fun unpackPalmDoc(data: ByteArray): ByteArray {
    // Two bytes become ten at most.
    val out = ByteArray(data.size * 5 + 8)
    var size = 0
    var at = 0
    while (at < data.size) {
        val byte = data.u8(at++)
        when {
            byte in 1..8 -> {
                val count = minOf(byte, data.size - at)
                data.copyInto(out, size, at, at + count)
                size += count
                at += count
            }

            byte < 0x80 -> {
                out[size++] = byte.toByte()
            }

            byte >= 0xC0 -> {
                out[size++] = ' '.code.toByte()
                out[size++] = (byte xor 0x80).toByte()
            }

            at < data.size -> {
                val pair = (byte shl 8) or data.u8(at++)
                val distance = (pair shr 3) and 0x7FF
                if (distance == 0 || distance > size) throw damagedBook()
                // It can overlap with what it writes.
                repeat((pair and 7) + 3) {
                    out[size] = out[size - distance]
                    size++
                }
            }
        }
    }
    return out.copyOf(size)
}

private const val MAX_DEPTH = 32
private const val MAX_PHRASES = 1_000_000

/** HUFF/CDIC: codes of up to 32 bits stand for phrases, which are packed the same way themselves. */
internal class HuffmanText(
    huff: ByteArray,
    cdics: List<ByteArray>,
) {
    private class Phrase(
        /** Null while it is unpacked, one that contains itself would never end. */
        var bytes: ByteArray?,
        var isPacked: Boolean,
    )

    /** For the first eight bits of a code: its length, whether that is certain, and the highest code of the length. */
    private val starts: IntArray

    /** The lowest and highest code of each length, moved to the left like the codes that are compared with them. */
    private val lowest = LongArray(33)
    private val highest = LongArray(33)
    private val phrases = ArrayList<Phrase>()
    private var phraseBytes = 0L

    init {
        if (huff.text(0, 4) != "HUFF") throw damagedBook()
        val startsAt = huff.u32(8)
        val lengthsAt = huff.u32(12)
        starts = IntArray(256) { huff.u32(startsAt + it * 4) }
        for (length in 1..32) {
            val at = lengthsAt + (length - 1) * 8
            lowest[length] = huff.u32(at).toUInt().toLong() shl (32 - length)
            highest[length] = lastOf(huff.u32(at + 4).toUInt().toLong(), length)
        }
        cdics.forEach(::addPhrases)
    }

    private fun lastOf(
        code: Long,
        length: Int,
    ) = ((code + 1) shl (32 - length)) - 1

    private fun addPhrases(cdic: ByteArray) {
        if (cdic.text(0, 4) != "CDIC") throw damagedBook()
        val total = cdic.u32(8)
        val bits = cdic.u32(12)
        if (bits !in 0..16 || total !in 0..MAX_PHRASES) throw damagedBook()
        repeat(minOf(1 shl bits, total - phrases.size)) { index ->
            val at = 16 + cdic.u16(16 + index * 2)
            val length = cdic.u16(at)
            val start = at + 2
            // Many can be at the same place in a file that was made to use up memory.
            val bytes = cdic.copyOfRange(start, start + (length and 0x7FFF)).also(::count)
            phrases += Phrase(bytes, isPacked = length and 0x8000 == 0)
        }
    }

    private fun count(bytes: ByteArray) {
        phraseBytes += bytes.size
        if (phraseBytes > MAX_TEXT_BYTES) throw damagedBook()
    }

    fun unpack(data: ByteArray): ByteArray = unpack(data, depth = 0)

    private fun unpack(
        data: ByteArray,
        depth: Int,
    ): ByteArray {
        if (depth > MAX_DEPTH) throw damagedBook()
        val out = ByteArrayOutputStream()
        val bits = data.size * 8
        var at = 0
        while (at < bits) {
            val code = data.bitsAt(at)
            val start = starts[(code ushr 24).toInt()]
            var length = start and 0x1F
            if (length == 0) throw damagedBook()
            val last = if (start and 0x80 != 0) {
                lastOf((start ushr 8).toLong(), length)
            } else {
                while (length <= 32 && code < lowest[length]) length++
                // The last byte is filled up with bits that mean nothing.
                if (length > 32) {
                    if (bits - at < 8) {
                        break
                    } else {
                        throw damagedBook()
                    }
                }
                highest[length]
            }
            at += length
            if (at > bits) break
            out.write(phraseAt((last - code) shr (32 - length), depth))
            if (out.size() > MAX_TEXT_BYTES) throw damagedBook()
        }
        return out.toByteArray()
    }

    private fun phraseAt(
        index: Long,
        depth: Int,
    ): ByteArray {
        if (index !in phrases.indices) throw damagedBook()
        val phrase = phrases[index.toInt()]
        val bytes = phrase.bytes ?: throw damagedBook()
        if (!phrase.isPacked) return bytes
        phrase.bytes = null
        return unpack(bytes, depth + 1).also {
            count(it)
            phrase.bytes = it
            phrase.isPacked = false
        }
    }

    /** The next 32 bits, with zeros after the end. */
    private fun ByteArray.bitsAt(at: Int): Long {
        var value = 0L
        for (index in at / 8..at / 8 + 4) value = (value shl 8) or (if (index < size) u8(index) else 0).toLong()
        return (value ushr (8 - at % 8)) and 0xFFFFFFFFL
    }
}
