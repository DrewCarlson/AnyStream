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
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

private const val START = 16
private const val UTF_8 = 65001
private const val HAS_METADATA = 0x40

/** 4096 bytes are usual. */
private const val MAX_TEXT_RECORD_BYTES = 1024 * 1024

/** The markup of the longest books is far below it. */
internal const val MAX_TEXT_BYTES = 40 * 1024 * 1024

/** The first record of a book, which tells where everything else is. A file can have a second one for its newer format. */
internal class MobiHeader(
    private val records: PalmDatabase,
    /** All numbers of records are relative to this one. */
    val start: Int,
) {
    private val data = records.read(start)
    private val hasHeader = data.size >= START + 8 && data.text(START, 4) == "MOBI"
    private val end = if (hasHeader) START + data.u32(START + 4) else START
    private val metadata = readMetadata()

    val isProtected: Boolean get() = data.u16(12) != 0

    /** Whether it is KF8, which is made like an EPUB. */
    val isKf8: Boolean get() = field(36) == 8

    /** The old files that only have a text say nothing about it. */
    val hasMarkup: Boolean get() = hasHeader

    val charset: Charset = if (field(28) == UTF_8) Charsets.UTF_8 else Charset.forName("windows-1252")

    /** The number at [offset], [NONE] when the header is shorter. */
    fun field(offset: Int): Int = if (offset + 4 <= minOf(end, data.size)) data.u32(offset) else NONE

    /** The record whose number is at [offset]. */
    fun record(offset: Int): Int? = field(offset).takeIf { it in 0 until records.size - start }?.let { it + start }

    val title: String?
        get() = text(503) ?: run {
            val offset = field(84)
            val length = field(88)
            if (offset < 0 || length <= 0 || offset > data.size - length) null else decode(data.copyOfRange(offset, offset + length))
        }

    /** What the metadata has as [type], in its order. */
    fun texts(type: Int): List<String> = metadata.filter { it.first == type }.mapNotNull { decode(it.second) }.distinct()

    fun text(type: Int): String? = texts(type).firstOrNull()

    fun number(type: Int): Int? =
        metadata
            .find { it.first == type && it.second.size == 4 }
            ?.second
            ?.u32(0)
            ?.takeIf { it >= 0 }

    private fun decode(bytes: ByteArray): String? = unescape(String(bytes, charset)).trim { it <= ' ' }.ifEmpty { null }

    private fun readMetadata(): List<Pair<Int, ByteArray>> {
        val flags = field(128)
        if (flags == NONE || flags and HAS_METADATA == 0 || end !in 0..data.size - 12 || data.text(end, 4) != "EXTH") return emptyList()
        val values = mutableListOf<Pair<Int, ByteArray>>()
        var at = end + 12
        for (index in 0 until data.u32(end + 8)) {
            if (at > data.size - 8) break
            val length = data.u32(at + 4)
            if (length < 8 || length > data.size - at) break
            values += data.u32(at) to data.copyOfRange(at + 8, at + length)
            at += length
        }
        return values
    }

    /** All of the markup, without what is only there for readers with little memory. */
    fun readText(): ByteArray {
        val unpack: (ByteArray) -> ByteArray = when (data.u16(0)) {
            1 -> {
                { bytes -> bytes }
            }

            2 -> {
                ::unpackPalmDoc
            }

            17480 -> {
                val first = record(112) ?: throw damagedBook()
                val count = field(116)
                if (count < 2 || count > records.size - first) throw damagedBook()
                HuffmanText(records.read(first), (first + 1 until first + count).map { records.read(it) })::unpack
            }

            else -> {
                throw damagedBook()
            }
        }
        val trailers = if (field(240) == NONE) 0 else field(240) and 0xFFFF
        val text = ByteArrayOutputStream()
        for (index in start + 1..start + data.u16(8)) {
            text.write(unpack(withoutTrailers(records.read(index, MAX_TEXT_RECORD_BYTES), trailers)))
            if (text.size() > MAX_TEXT_BYTES) throw BookException("The text of the book is too large")
        }
        return text.toByteArray()
    }
}

/** Each bit of [flags] but the lowest stands for data at the end, whose size comes last. */
internal fun withoutTrailers(
    record: ByteArray,
    flags: Int,
): ByteArray {
    var end = record.size
    repeat((flags shr 1).countOneBits()) {
        var size = 0
        for (at in maxOf(0, end - 4) until end) {
            val byte = record.u8(at)
            if (byte and 0x80 != 0) size = 0
            size = (size shl 7) or (byte and 0x7F)
        }
        end = (end - size).coerceAtLeast(0)
    }
    // The rest of a letter that the next record starts with as well.
    if (flags and 1 != 0 && end > 0) end = (end - (record.u8(end - 1) and 3) - 1).coerceAtLeast(0)
    return if (end == record.size) record else record.copyOf(end)
}

private val ENTITY = Regex("&(?:(amp|lt|gt|quot|apos)|#(\\d{1,7})|#x([0-9a-fA-F]{1,6}));")
private val ENTITIES = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'")

/** Titles are often written like in HTML. */
internal fun unescape(text: String): String =
    ENTITY.replace(text) { match ->
        val (name, decimal, hex) = match.destructured
        val code = decimal.toIntOrNull() ?: hex.toIntOrNull(16)
        Regex.escapeReplacement(ENTITIES[name] ?: code?.takeIf(Character::isValidCodePoint)?.let(Character::toString) ?: match.value)
    }
