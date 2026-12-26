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

private const val HEADER_BYTES = 56
private const val MAX_ENTRIES = 500_000

internal class IndexEntry(
    val name: String,
    private val values: Map<Int, List<Int>>,
) {
    operator fun get(
        tag: Int,
        index: Int = 0,
    ): Int? = values[tag]?.getOrNull(index)
}

/** A table in a MOBI file, whose rows have numbers and refer to texts. */
internal class MobiIndex private constructor(
    val entries: List<IndexEntry>,
    private val texts: List<ByteArray>,
) {
    /** Which bits of the control bytes say how often the values of a tag are there. */
    private class Tag(
        val id: Int,
        val valuesPerEntry: Int,
        val mask: Int,
        val isEndOfByte: Boolean,
    )

    private class Reader(
        private val data: ByteArray,
        var at: Int,
        private val end: Int,
    ) {
        val hasNext: Boolean get() = at < end

        /** Seven bits in each byte, the last one has the highest bit. */
        fun next(): Int {
            var value = 0
            while (true) {
                if (!hasNext) throw damagedBook()
                val byte = data.u8(at++)
                value = (value shl 7) or (byte and 0x7F)
                if (byte and 0x80 != 0) return value
            }
        }
    }

    fun textAt(offset: Int): ByteArray? {
        val data = texts.getOrNull(offset shr 16) ?: return null
        val reader = Reader(data, offset and 0xFFFF, data.size)
        val length = reader.next()
        if (length !in 0..data.size - reader.at) throw damagedBook()
        return data.copyOfRange(reader.at, reader.at + length)
    }

    companion object {
        /** @param first the number of the record with the header of the index. */
        fun read(
            records: PalmDatabase,
            first: Int,
        ): MobiIndex {
            val header = readRecord(records, first)
            val count = header.u32(24)
            val textCount = header.u32(52)
            if (count < 0 || textCount < 0 || count.toLong() + textCount >= records.size - first) throw damagedBook()
            val tagsAt = header.u32(4)
            if (header.text(tagsAt, 4) != "TAGX") throw damagedBook()
            val controlBytes = header.u32(tagsAt + 8)
            val tags = (tagsAt + 12 until tagsAt + header.u32(tagsAt + 4) step 4).map { at ->
                Tag(header.u8(at), header.u8(at + 1), header.u8(at + 2), isEndOfByte = header.u8(at + 3) == 1)
            }
            val entries = mutableListOf<IndexEntry>()
            for (record in first + 1..first + count) {
                val data = readRecord(records, record)
                val positionsAt = data.u32(20)
                var start = data.u16(positionsAt + 4)
                val size = data.u32(24)
                if (size < 0 || entries.size + size > MAX_ENTRIES) throw damagedBook()
                for (index in 1..size) {
                    val end = if (index == size) positionsAt else data.u16(positionsAt + 4 + index * 2)
                    if (start < HEADER_BYTES || start >= end || end > data.size) throw damagedBook()
                    entries += readEntry(data, start, end, tags, controlBytes)
                    start = end
                }
            }
            return MobiIndex(entries, (first + count + 1..first + count + textCount).map { records.read(it) })
        }

        private fun readRecord(
            records: PalmDatabase,
            index: Int,
        ): ByteArray = records.read(index).also { if (it.size < HEADER_BYTES || it.text(0, 4) != "INDX") throw damagedBook() }

        private fun readEntry(
            data: ByteArray,
            start: Int,
            end: Int,
            tags: List<Tag>,
            controlBytes: Int,
        ): IndexEntry {
            val nameLength = data.u8(start)
            var control = start + 1 + nameLength
            if (controlBytes !in 0..end - control) throw damagedBook()
            val reader = Reader(data, control + controlBytes, end)
            // First the sizes of all tags, then their values.
            val present = tags.mapNotNull { tag ->
                if (tag.isEndOfByte) {
                    control++
                    return@mapNotNull null
                }
                val bits = data.u8(control) and tag.mask
                when {
                    bits == 0 -> null

                    // It doesn't fit into the bits.
                    bits == tag.mask && tag.mask.countOneBits() > 1 -> Triple(tag, 0, reader.next())

                    else -> Triple(tag, bits shr tag.mask.countTrailingZeroBits(), 0)
                }
            }
            val values = present.associate { (tag, count, bytes) ->
                val valuesEnd = reader.at + bytes
                val numbers = mutableListOf<Int>()
                repeat(count * tag.valuesPerEntry) { numbers += reader.next() }
                while (reader.at < valuesEnd) numbers += reader.next()
                tag.id to numbers
            }
            return IndexEntry(data.text(start + 1, nameLength), values)
        }
    }
}
