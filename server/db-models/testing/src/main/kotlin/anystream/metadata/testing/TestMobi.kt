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

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.writeBytes

private const val HEADER_BYTES = 280
private const val RECORD_BYTES = 4_096

enum class MobiCompression(
    val id: Int,
) {
    NONE(1),
    PALM_DOC(2),
    HUFFMAN(17480),
}

/** What the header of a MOBI file says. The values of [metadata] are texts or numbers. */
class MobiInfo(
    val title: String = "The Title",
    val metadata: List<Pair<Int, Any>> = listOf(100 to "An Author"),
    val compression: MobiCompression = MobiCompression.NONE,
    val charset: Charset = Charsets.UTF_8,
    val encryption: Int = 0,
    /** Whether the text records have more data at their end, which has to be ignored. */
    val hasTrailers: Boolean = false,
)

/** @param position where it starts, or the number of the fragment in a KF8 file. */
class MobiLine(
    val title: String,
    val position: Int,
    val level: Int = 0,
    /** In the fragment. */
    val offset: Int = 0,
)

/** @param fragments the texts that are put into the [skeleton] at a position of the finished chapter. */
class Kf8Chapter(
    val skeleton: String,
    val fragments: List<Pair<Int, String>> = emptyList(),
)

/** The records of a book in the old format. The links in the [markup] have to be right already. */
fun mobi6Records(
    markup: String,
    info: MobiInfo = MobiInfo(),
    resources: List<ByteArray> = emptyList(),
    contents: List<MobiLine> = emptyList(),
): List<ByteArray> {
    val records = RecordList(markup.toByteArray(info.charset), info)
    if (contents.isNotEmpty()) {
        val rows = contents.map { listOf(1 to listOf(it.position), 2 to listOf(0), 4 to listOf(it.level)) }
        records.numbers[244] = records.addIndex(
            listOf(IndexTag(1, 1, 1), IndexTag(2, 1, 2), IndexTag(3, 1, 4), IndexTag(4, 1, 8)),
            contents.mapIndexed { index, _ -> "$index" to rows[index] },
            contents.map { it.title.toByteArray(info.charset) },
        )
    }
    records.addResources(resources)
    return records.finish(version = 6)
}

/** The records of a book in the new format. The [flows] are its styles and drawings, which are numbered from 1. */
fun kf8Records(
    chapters: List<Kf8Chapter>,
    info: MobiInfo = MobiInfo(),
    flows: List<String> = emptyList(),
    resources: List<ByteArray> = emptyList(),
    contents: List<MobiLine> = emptyList(),
): List<ByteArray> {
    val text = ByteArrayOutputStream()
    val skeletons = mutableListOf<Pair<String, List<Pair<Int, List<Int>>>>>()
    val fragments = mutableListOf<Pair<String, List<Pair<Int, List<Int>>>>>()
    chapters.forEachIndexed { index, chapter ->
        val start = text.size()
        val skeleton = chapter.skeleton.toByteArray(info.charset)
        text.write(skeleton)
        // Real files have both of them twice.
        val place = listOf(start, skeleton.size)
        skeletons += "SKEL%010d".format(index) to listOf(1 to List(2) { chapter.fragments.size }, 6 to place + place)
        var length = 0
        chapter.fragments.forEach { (position, fragment) ->
            val bytes = fragment.toByteArray(info.charset)
            text.write(bytes)
            val values = listOf(3 to listOf(index), 4 to listOf(fragments.size), 6 to listOf(length, bytes.size))
            fragments += "%010d".format(start + position) to values
            length += bytes.size
        }
    }
    val sections = mutableListOf(0 to text.size())
    flows.forEach { flow ->
        val start = text.size()
        text.write(flow.toByteArray(info.charset))
        sections += start to text.size()
    }
    val records = RecordList(text.toByteArray(), info)
    records.numbers[252] = records.addIndex(listOf(IndexTag(1, 1, 3), IndexTag(6, 2, 12)), skeletons)
    if (fragments.isNotEmpty()) {
        records.numbers[248] = records.addIndex(listOf(IndexTag(3, 1, 2), IndexTag(4, 1, 4), IndexTag(6, 2, 8)), fragments)
    }
    if (contents.isNotEmpty()) {
        records.numbers[244] = records.addIndex(
            listOf(IndexTag(3, 1, 4), IndexTag(4, 1, 8), IndexTag(6, 2, 16)),
            contents.mapIndexed { index, line -> "$index" to listOf(4 to listOf(line.level), 6 to listOf(line.position, line.offset)) },
            contents.map { it.title.toByteArray(info.charset) },
        )
    }
    records.addResources(resources)
    val places = sections.flatMap { it.toList() }.toIntArray()
    records.numbers[192] = records.add("FDST".encodeToByteArray() + ints(12, sections.size) + ints(*places))
    records.numbers[196] = sections.size
    return records.finish(version = 8)
}

/** A file with a book in both formats. The metadata of [old] needs the number of the new header as 121, see [NEW_START]. */
fun combinedMobiRecords(
    old: List<ByteArray>,
    new: List<ByteArray>,
): List<ByteArray> {
    val header = old.first().copyOf()
    val at = header.indexOf(ints(121, 12, NEW_START))
    ints(old.size + 1).copyInto(header, at + 8)
    return listOf(header) + old.drop(1) + "BOUNDARY".encodeToByteArray() + new
}

const val NEW_START = 0x01020304

/** Writes [records] without checking them. */
fun writeMobi(
    file: Path,
    records: List<ByteArray>,
    type: String = "BOOKMOBI",
): Path {
    val out = ByteArrayOutputStream()
    out.write("The_name".encodeToByteArray().copyOf(60))
    out.write(type.encodeToByteArray())
    out.write(ByteArray(8))
    out.write(shorts(records.size))
    var offset = 78 + records.size * 8 + 2
    records.forEachIndexed { index, record ->
        out.write(ints(offset, index * 2))
        offset += record.size
    }
    out.write(ByteArray(2))
    records.forEach(out::write)
    file.createParentDirectories()
    file.writeBytes(out.toByteArray())
    return file
}

/** Like the fonts in KF8 files, whose start is mixed with a key. */
fun mobiFont(font: ByteArray): ByteArray {
    val key = "key".encodeToByteArray()
    val mixed = ByteArray(font.size) { if (it < 1_040) (font[it].toInt() xor key[it % key.size].toInt()).toByte() else font[it] }
    return "FONT".encodeToByteArray() + ints(font.size, 2, 24 + key.size, key.size, 24) + key + mixed
}

private class IndexTag(
    val id: Int,
    val valuesPerEntry: Int,
    val mask: Int,
)

private class RecordList(
    text: ByteArray,
    private val info: MobiInfo,
) {
    private val records = mutableListOf(ByteArray(0))
    private val textSize = text.size
    private val textRecords: Int

    /** Of the header, by their offsets. */
    val numbers = mutableMapOf<Int, Int>()

    init {
        val huffman = TestHuffman()
        val starts = text.indices step RECORD_BYTES
        textRecords = starts.count()
        for (start in starts) {
            val end = minOf(start + RECORD_BYTES, text.size)
            val part = text.copyOfRange(start, end)
            val packed = when (info.compression) {
                MobiCompression.NONE -> part
                MobiCompression.PALM_DOC -> packPalmDoc(part)
                MobiCompression.HUFFMAN -> huffman.pack(part)
            }
            // The rest of a letter in two records, and something else.
            val rest = text.drop(end).takeWhile { info.charset == Charsets.UTF_8 && it.toInt() and 0xC0 == 0x80 }.toByteArray()
            val trailers = rest + rest.size.toByte() + "index".encodeToByteArray() + (0x80 or 6).toByte()
            add(if (info.hasTrailers) packed + trailers else packed)
        }
        if (info.compression == MobiCompression.HUFFMAN) {
            numbers[112] = add(huffman.huff)
            huffman.cdics.forEach(::add)
            numbers[116] = 1 + huffman.cdics.size
        }
    }

    fun add(record: ByteArray): Int {
        records += record
        return records.lastIndex
    }

    fun addResources(resources: List<ByteArray>) {
        resources.map(::add).firstOrNull()?.let { numbers[108] = it }
    }

    /** The offsets of the [texts] are added to the rows as tag 3. */
    fun addIndex(
        tags: List<IndexTag>,
        rows: List<Pair<String, List<Pair<Int, List<Int>>>>>,
        texts: List<ByteArray> = emptyList(),
    ): Int {
        val table = ByteArrayOutputStream()
        val offsets = texts.map { text -> table.size().also { table.write(number(text.size) + text) } }
        val entries = rows.mapIndexed { index, (name, values) ->
            val all = values.toMap() + (if (offsets.isEmpty()) emptyMap() else mapOf(3 to listOf(offsets[index])))
            val sizes = ByteArrayOutputStream()
            val data = ByteArrayOutputStream()
            var control = 0
            tags.forEach { tag ->
                val numbers = all[tag.id].orEmpty()
                val packed = numbers.map(::number).fold(ByteArray(0), ByteArray::plus)
                val bits = (numbers.size / tag.valuesPerEntry) shl tag.mask.countTrailingZeroBits()
                if (tag.mask.countOneBits() > 1 && bits >= tag.mask) sizes.write(number(packed.size))
                control = control or minOf(bits, tag.mask)
                data.write(packed)
            }
            byteArrayOf(name.length.toByte()) + name.encodeToByteArray() + control.toByte() + sizes.toByteArray() + data.toByteArray()
        }
        val tagTable = tags.flatMap { listOf(it.id, it.valuesPerEntry, it.mask, 0) } + listOf(0, 0, 0, 1)
        val tagBytes = "TAGX".encodeToByteArray() + ints(12 + tagTable.size, 1) + tagTable.map(Int::toByte).toByteArray()
        val header = add(indexHeader(start = 192, count = 1, textCount = if (texts.isEmpty()) 0 else 1) + tagBytes)
        val body = entries.fold(ByteArray(0), ByteArray::plus)
        val positions = entries.runningFold(192) { at, entry -> at + entry.size }.dropLast(1)
        add(indexHeader(192 + body.size, entries.size, 0) + body + "IDXT".encodeToByteArray() + shorts(*positions.toIntArray()))
        if (texts.isNotEmpty()) add(table.toByteArray())
        return header
    }

    private fun indexHeader(
        start: Int,
        count: Int,
        textCount: Int,
    ): ByteArray =
        ByteArray(192).also {
            "INDX".encodeToByteArray().copyInto(it)
            ints(192, 0, 0, 0, start, count, 65001, -1, 0, 0, 0, 0, textCount).copyInto(it, 4)
        }

    fun finish(version: Int): List<ByteArray> {
        val metadata = info.metadata.map { (type, value) ->
            val bytes = if (value is Int) ints(value) else value.toString().toByteArray(info.charset)
            ints(type, 8 + bytes.size) + bytes
        }
        val metadataBytes = metadata.fold(ByteArray(0), ByteArray::plus)
        val title = info.title.toByteArray(info.charset)
        val header = ByteArray(HEADER_BYTES)

        fun put(
            at: Int,
            vararg values: Int,
        ) = ints(*values).copyInto(header, at)
        shorts(info.compression.id, 0).copyInto(header)
        put(4, textSize)
        shorts(textRecords, RECORD_BYTES, info.encryption, 0).copyInto(header, 8)
        "MOBI".encodeToByteArray().copyInto(header, 16)
        put(20, HEADER_BYTES - 16, 2, if (info.charset == Charsets.UTF_8) 65001 else 1252, 1, version)
        put(84, HEADER_BYTES + 12 + metadataBytes.size, title.size)
        listOf(108, 112, 192, 244, 248, 252).forEach { put(it, -1) }
        put(128, 0x40)
        put(240, if (info.hasTrailers) 3 else 0)
        numbers.forEach { (at, value) -> put(at, value) }
        records[0] = header + "EXTH".encodeToByteArray() + ints(12 + metadataBytes.size, metadata.size) + metadataBytes + title
        return records + byteArrayOf(0xE9.toByte(), 0x8E.toByte(), 0x0D, 0x0A)
    }
}

/** Copies what is there already where it can. */
private fun packPalmDoc(data: ByteArray): ByteArray {
    val out = ByteArrayOutputStream()
    var at = 0
    while (at < data.size) {
        val copy = (1..minOf(at, 2_047)).firstNotNullOfOrNull { distance ->
            val length = (0 until minOf(10, data.size - at)).takeWhile { data[at + it] == data[at + it - distance] }.size
            if (length >= 3) distance to length else null
        }
        val byte = data[at].toInt() and 0xFF
        val next = data.getOrNull(at + 1)?.toInt() ?: 0
        when {
            copy != null -> {
                val (distance, length) = copy
                out.write(shorts(0x8000 or (distance shl 3) or (length - 3)))
                at += length
            }

            byte == ' '.code && next in 0x40..0x7F -> {
                out.write(next xor 0x80)
                at += 2
            }

            byte == 0 || byte in 9..0x7F -> {
                out.write(byte)
                at++
            }

            else -> {
                out.write(1)
                out.write(byte)
                at++
            }
        }
    }
    return out.toByteArray()
}

/** Codes of eight and nine bits for all bytes, and for some words that are packed themselves. */
private class TestHuffman {
    private val words = listOf("chapter", "First chapter", "</p><p>").map(String::encodeToByteArray)
    private val codeCount = 272

    val huff: ByteArray = run {
        val starts = IntArray(256) { if (it >= 0x10) (0xFF shl 8) or 0x80 or 8 else 9 }
        val lengths = IntArray(64).also { it[8 * 2 + 1] = codeCount - 1 }
        "HUFF".encodeToByteArray() + ints(24, 24, 24 + 1_024, 0, 0) + ints(*starts) + ints(*lengths)
    }

    val cdics: List<ByteArray> = run {
        val bytes = List(256) { byteArrayOf(it.toByte()) to 0x8000 }
        val phrases = bytes + words.map { word -> pack(word, words.takeWhile { it !== word }) to 0 }
        (phrases + List(codeCount - phrases.size) { ByteArray(0) to 0x8000 }).chunked(256).map { part ->
            val offsets = part.runningFold(part.size * 2) { at, (phrase) -> at + 2 + phrase.size }.dropLast(1)
            val data = part.map { (phrase, flag) -> shorts(phrase.size or flag) + phrase }.fold(ByteArray(0), ByteArray::plus)
            "CDIC".encodeToByteArray() + ints(16, codeCount, 8) + shorts(*offsets.toIntArray()) + data
        }
    }

    fun pack(
        data: ByteArray,
        known: List<ByteArray> = words,
    ): ByteArray {
        val bits = StringBuilder()
        var at = 0
        while (at < data.size) {
            val word = known.lastOrNull { word -> word.indices.all { data.getOrNull(at + it) == word[it] } }
            val index = if (word == null) data[at].toInt() and 0xFF else 256 + words.indexOf(word)
            bits.append(if (index < 240) (255 - index).toBits(8) else (codeCount - 1 - index).toBits(9))
            at += word?.size ?: 1
        }
        return bits.chunked(8).map { it.padEnd(8, '0').toInt(2).toByte() }.toByteArray()
    }

    private fun Int.toBits(count: Int) = toString(2).padStart(count, '0')
}

private fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply { values.forEach(::putInt) }.array()

private fun shorts(vararg values: Int): ByteArray =
    ByteBuffer.allocate(values.size * 2).apply { values.forEach { putShort(it.toShort()) } }.array()

/** Seven bits in each byte, the last one has the highest bit. */
private fun number(value: Int): ByteArray {
    val bytes = generateSequence(value) { (it ushr 7).takeIf { rest -> rest > 0 } }.map { (it and 0x7F).toByte() }.toList().reversed()
    return bytes.toByteArray().also { it[it.lastIndex] = (it.last().toInt() or 0x80).toByte() }
}

private fun ByteArray.indexOf(other: ByteArray): Int =
    (0..size - other.size).first { at -> other.indices.all { this[at + it] == other[it] } }
