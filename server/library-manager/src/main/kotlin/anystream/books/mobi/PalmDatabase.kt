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

import anystream.books.BookException
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.inputStream

private const val HEADER_BYTES = 78
private const val TYPE_OFFSET = 60
private const val TYPE_BYTES = 8
private const val MAX_RECORD_BYTES = 64 * 1024 * 1024

/** A book with a MOBI header, and the older one that only has a text. */
private val TYPES = setOf("BOOKMOBI", "TEXtREAd")

/** Whether the content is that of a MOBI, AZW, AZW3 or PRC file. */
internal fun Path.isMobi(): Boolean {
    val start = inputStream().use { it.readNBytes(HEADER_BYTES) }
    return start.size == HEADER_BYTES && start.text(TYPE_OFFSET, TYPE_BYTES) in TYPES
}

/** The records of a Palm database, which contains everything of a MOBI file. They never overlap. */
internal class PalmDatabase private constructor(
    private val channel: SeekableByteChannel,
) : Closeable {
    /** Where each record starts, and the end of the file. */
    private val offsets: LongArray

    init {
        val header = readAt(0, HEADER_BYTES)
        val count = header.u16(HEADER_BYTES - 2)
        val list = readAt(HEADER_BYTES.toLong(), count * 8)
        offsets = LongArray(count + 1) { if (it < count) list.u32(it * 8).toUInt().toLong() else channel.size() }
        if (count == 0 || offsets.first() < HEADER_BYTES || (1..count).any { offsets[it] < offsets[it - 1] }) throw damagedBook()
    }

    val size: Int get() = offsets.size - 1

    fun read(
        index: Int,
        maxBytes: Int = MAX_RECORD_BYTES,
    ): ByteArray {
        val bytes = sizeOf(index)
        if (bytes > maxBytes) throw BookException("A part of the file is too large")
        return readAt(offsets[index], bytes.toInt())
    }

    /** No more than the first [bytes] of a record. */
    fun readStart(
        index: Int,
        bytes: Int,
    ): ByteArray = readAt(offsets[index], minOf(sizeOf(index), bytes.toLong()).toInt())

    private fun sizeOf(index: Int): Long {
        if (index !in 0 until size) throw damagedBook()
        return offsets[index + 1] - offsets[index]
    }

    private fun readAt(
        offset: Long,
        bytes: Int,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(bytes)
        channel.position(offset)
        while (buffer.hasRemaining()) {
            if (channel.read(buffer) < 0) throw damagedBook()
        }
        return buffer.array()
    }

    override fun close() = channel.close()

    companion object {
        fun open(file: Path): PalmDatabase {
            val channel = Files.newByteChannel(file)
            try {
                return PalmDatabase(channel)
            } catch (e: Throwable) {
                channel.close()
                throw e
            }
        }
    }
}

internal fun damagedBook() = BookException("The file is damaged")

// All numbers are big endian. Reading outside of a record fails like any other damage.

internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xFF

internal fun ByteArray.u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)

/** Negative for [NONE] and for numbers that are too large to be valid. */
internal fun ByteArray.u32(at: Int): Int = (u16(at) shl 16) or u16(at + 2)

internal fun ByteArray.text(
    at: Int,
    length: Int,
): String = String(this, at, minOf(length, size - at), Charsets.ISO_8859_1)

/** What headers have in the place of a missing number. */
internal const val NONE = -1
