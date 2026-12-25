/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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
package anystream.disc

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteRecursively
import kotlin.io.path.readLines
import kotlin.io.path.setLastModifiedTime
import kotlin.io.path.writeBytes
import kotlin.io.path.writeText

private const val SECTOR = 2048

/** In sectors. */
private class TestCell(
    val minutes: Int,
    val first: Int,
    val last: Int,
    val flags: Int = 0,
)

/** The index of a PAL title set with sound in English and subtitles in German, and a chapter for every cell. */
private fun titleSet(vararg cells: TestCell): ByteArray {
    val ifo = ByteBuffer.allocate(3 * SECTOR)
    val table = SECTOR
    val chain = table + 0x100
    val chapters = 0x200
    val playback = 0x300

    fun time(minutes: Int) = (minutes / 60 shl 24) or (minutes % 60 / 10 shl 20) or (minutes % 10 shl 16) or 0x40
    ifo.put(0, "DVDVIDEO-VTS".toByteArray())
    ifo.putInt(0xCC, 1)
    ifo.put(0x200, 0x1C)
    ifo.putShort(0x202, 1)
    ifo.put(0x206, "en".toByteArray())
    ifo.putShort(0x254, 1)
    ifo.put(0x258, "de".toByteArray())
    ifo.putShort(table, 1)
    ifo.putInt(table + 12, 0x100)
    ifo.put(chain + 2, cells.size.toByte())
    ifo.put(chain + 3, cells.size.toByte())
    ifo.putInt(chain + 4, time(cells.sumOf { it.minutes }))
    ifo.put(chain + 0x0C, 0x80.toByte())
    ifo.putInt(chain + 0x1C, 1 shl 31)
    ifo.putShort(chain + 0xE6, chapters.toShort())
    ifo.putShort(chain + 0xE8, playback.toShort())
    cells.forEachIndexed { index, cell ->
        ifo.put(chain + chapters + index, (index + 1).toByte())
        val offset = chain + playback + index * 24
        ifo.put(offset, cell.flags.toByte())
        ifo.putInt(offset + 4, time(cell.minutes))
        ifo.putInt(offset + 8, cell.first)
        ifo.putInt(offset + 16, cell.last)
        ifo.putInt(offset + 20, cell.last)
    }
    return ifo.array()
}

/** Times are in seconds, streams are the id, the kind and the language. */
private class TestItem(
    val clip: String,
    val start: Int,
    val end: Int,
    val streams: List<Triple<Int, Int, String>>,
)

private fun bytes(block: DataOutputStream.() -> Unit): ByteArray =
    ByteArrayOutputStream().also { DataOutputStream(it).block() }.toByteArray()

/** @param marks the index of the item and the time in its clip, in seconds. */
private fun playlist(
    items: List<TestItem>,
    marks: List<Pair<Int, Int>> = emptyList(),
): ByteArray {
    val list = bytes {
        writeShort(0)
        writeShort(items.size)
        writeShort(0)
        items.forEach { item ->
            val streams = bytes {
                writeShort(0)
                // One video, then sound and subtitles.
                writeByte(1)
                writeByte(item.streams.count { it.second in 0x80..0x86 })
                writeByte(item.streams.count { it.second == 0x90 })
                write(ByteArray(9))
                item.streams.forEach { (id, kind, language) ->
                    writeByte(9)
                    writeByte(1)
                    writeShort(id)
                    write(ByteArray(6))
                    writeByte(5)
                    writeByte(kind)
                    if (kind == 0x90) {
                        writeBytes(language)
                        writeByte(0)
                    } else {
                        writeByte(0)
                        writeBytes(language.padEnd(3, '\u0000'))
                    }
                }
            }
            writeShort(34 + streams.size)
            writeBytes("${item.clip}M2TS")
            writeShort(1)
            writeByte(0)
            writeInt(item.start * 45_000)
            writeInt(item.end * 45_000)
            write(ByteArray(12))
            writeShort(streams.size)
            write(streams)
        }
    }
    return bytes {
        writeBytes("MPLS0200")
        writeInt(40)
        writeInt(40 + 4 + list.size)
        write(ByteArray(24))
        writeInt(list.size)
        write(list)
        writeInt(2 + marks.size * 14)
        writeShort(marks.size)
        marks.forEach { (item, time) ->
            writeByte(0)
            writeByte(1)
            writeShort(item)
            writeInt(time * 45_000)
            write(ByteArray(6))
        }
    }
}

/** Two packets, the first one lists the streams by their id and kind. */
private fun clip(vararg streams: Pair<Int, Int>): ByteArray {
    val packets = ByteBuffer.allocate(2 * 192)
    packets.put(192 + 4, 0x47)
    packets.position(4)
    packets
        .put(0x47)
        .put(0x41)
        .put(0)
        .put(0x10)
        .put(0)
    packets.put(2).putShort((13 + streams.size * 5).toShort()).put(ByteArray(9))
    streams.forEach { (id, kind) -> packets.put(kind.toByte()).putShort(id.toShort()).putShort(0) }
    return packets.array()
}

@OptIn(ExperimentalPathApi::class)
class DiscTest :
    FunSpec({
        lateinit var root: Path

        beforeTest { root = Files.createTempDirectory("disc") }
        afterTest { root.deleteRecursively() }

        fun write(
            path: String,
            content: ByteArray = ByteArray(0),
        ): Path =
            root.resolve(path).apply {
                parent.createDirectories()
                writeBytes(content)
            }

        fun sectors(count: Int) = ByteArray(count * SECTOR)

        fun open(folder: String): Disc = openDisc(root.resolve(folder))

        fun failure(folder: String): String? = shouldThrow<DiscException> { open(folder) }.message

        test("only folders with the contents of a disc are one") {
            root.resolve("empty/VIDEO_TS").createDirectories().isDiscFolder() shouldBe false
            root.resolve("empty/BDMV").createDirectories().isDiscFolder() shouldBe false
            write("A/video_ts/vts_01_0.ifo").parent.isDiscFolder() shouldBe true
            root
                .resolve("B/BDMV/PLAYLIST")
                .createDirectories()
                .parent
                .isDiscFolder() shouldBe true
            write("C/VTS_01_0.IFO").parent.isDiscFolder() shouldBe false
        }

        test("the longest title of a DVD is played, with its languages and chapters") {
            write("A/VIDEO_TS/VTS_01_0.IFO", titleSet(TestCell(5, 0, 1)))
            write("A/VIDEO_TS/VTS_01_1.VOB", sectors(2))
            val cells = arrayOf(TestCell(10, 0, 9), TestCell(20, 10, 19), TestCell(5, 20, 29, flags = 0x02))
            write("A/VIDEO_TS/VTS_02_0.IFO", titleSet(*cells))
            write("A/VIDEO_TS/VTS_02_0.VOB", sectors(1))
            val vobs = listOf(20, 10).mapIndexed { index, count -> write("A/VIDEO_TS/VTS_02_${index + 1}.VOB", sectors(count)) }

            val disc = open("A/VIDEO_TS")

            disc.bitrate shouldBe 30L * SECTOR * 8 / (35 * 60)
            disc.script.readLines().filterNot { it.startsWith("stream_extradata") } shouldBe
                """
                ffconcat version 1.0
                stream
                exact_stream_id 0x1e0
                stream
                exact_stream_id 0x80
                stream_meta language eng
                stream
                exact_stream_id 0x20
                stream_codec dvd_subtitle
                stream_meta language deu
                file 'subfile:concat:${vobs[0]}|${vobs[1]}'
                option start 0
                option end 40960
                duration 1800.000000
                file 'subfile:concat:${vobs[0]}|${vobs[1]}'
                option start 40960
                option end 61440
                duration 300.000000
                chapter 1 0.000000 600.000000
                chapter 2 600.000000 1800.000000
                chapter 3 1800.000000 2100.000000
                """.trimIndent().lines()
            open("A/VIDEO_TS").script shouldBe disc.script
        }

        test("a DVD that can't be played says why") {
            write("missing/VIDEO_TS/VTS_01_0.IFO", titleSet(TestCell(10, 0, 9)))
            write("missing/VIDEO_TS/VTS_01_1.VOB", sectors(5))
            failure("missing/VIDEO_TS") shouldBe "Some of the DVD's files are missing or incomplete"

            write("reversed/VIDEO_TS/VTS_01_0.IFO", titleSet(TestCell(10, 9, 0)))
            write("reversed/VIDEO_TS/VTS_01_1.VOB", sectors(10))
            failure("reversed/VIDEO_TS") shouldBe "Some of the DVD's files are missing or incomplete"

            write("angles/VIDEO_TS/VTS_01_0.IFO", titleSet(TestCell(10, 0, 9, flags = 0x04)))
            write("angles/VIDEO_TS/VTS_01_1.VOB", sectors(10))
            failure("angles/VIDEO_TS") shouldBe "DVDs with several angles or versions of a movie in the same files aren't supported"

            write("damaged/VIDEO_TS/VTS_01_0.IFO", titleSet(TestCell(10, 0, 9)).copyOf(SECTOR + 1))
            failure("damaged/VIDEO_TS") shouldBe "Couldn't find a movie on the DVD"

            val scrambled = ByteBuffer.wrap(sectors(10)).putInt(5 * SECTOR + 14, 0x1E0).put(5 * SECTOR + 20, 0x90.toByte())
            write("encrypted/VIDEO_TS/VTS_01_0.IFO", titleSet(TestCell(10, 0, 9)))
            write("encrypted/VIDEO_TS/VTS_01_1.VOB", scrambled.array())
            failure("encrypted/VIDEO_TS") shouldBe ENCRYPTED
        }

        test("the longest complete playlist of a Blu-ray is played, without the logo in front of it") {
            val video = Triple(0x1011, 0x1B, "")
            val streams = listOf(video, Triple(0x1100, 0x83, "eng"), Triple(0x1200, 0x90, "deu"))
            val items = listOf(TestItem("00001", 0, 30, listOf(video)), TestItem("00002", 600, 4200, streams))
            write("Don't/BDMV/PLAYLIST/00001.mpls", playlist(items, marks = listOf(0 to 0, 1 to 600, 1 to 2400)))
            write("Don't/BDMV/PLAYLIST/00002.mpls", playlist(listOf(TestItem("00003", 0, 9000, streams))))
            write("Don't/BDMV/PLAYLIST/00003.mpls", "MPLS".toByteArray())
            write("Don't/BDMV/STREAM/00001.m2ts", clip(0x1011 to 0x1B))
            write("Don't/BDMV/STREAM/00002.m2ts", clip(0x1011 to 0x1B, 0x1100 to 0x83, 0x1200 to 0x90))

            val disc = open("Don't/BDMV")

            disc.script.readLines() shouldBe
                """
                ffconcat version 1.0
                file '$root/Don'\''t/BDMV/STREAM/00002.m2ts'
                inpoint 600.000000
                outpoint 4200.000000
                duration 3600.000000
                chapter 1 0.000000 1800.000000
                chapter 2 1800.000000 3600.000000
                """.trimIndent().lines()
            // FFmpeg has two streams for TrueHD.
            (0..4).map(disc::languageOf) shouldBe listOf(null, "eng", "eng", "deu", null)
        }

        test("a Blu-ray that can't be played says why") {
            val items = listOf(TestItem("00001", 0, 600, listOf(Triple(0x1011, 0x1B, ""))))
            write("missing/BDMV/PLAYLIST/00001.mpls", playlist(items))
            failure("missing/BDMV") shouldBe "Couldn't find a movie on the Blu-ray, or its files are incomplete"

            write("encrypted/BDMV/PLAYLIST/00001.mpls", playlist(items))
            write("encrypted/BDMV/STREAM/00001.m2ts", clip(0x1011 to 0x1B).also { it[192 + 4] = 1 })
            failure("encrypted/BDMV") shouldBe ENCRYPTED
        }

        test("the version changes with the files of the disc, not with others next to them") {
            fun writeAt(
                path: String,
                content: String,
                time: Long,
            ) = write(path).apply {
                writeText(content)
                setLastModifiedTime(FileTime.fromMillis(time))
            }
            val index = writeAt("A/VIDEO_TS/VTS_01_0.IFO", "12", time = 5_000)
            writeAt("A/VIDEO_TS/VTS_01_1.VOB", "123", time = 3_000)
            writeAt("A/VIDEO_TS/.info", "1234", time = 9_000)
            val folder = index.parent
            folder.readFileVersion() shouldBe FileVersion(5, 5_000)
            index.readFileVersion() shouldBe FileVersion(2, 5_000)

            writeAt("A/VIDEO_TS/VTS_01_2.VOB", "1", time = 6_000)
            folder.readFileVersion() shouldBe FileVersion(6, 6_000)
        }

        test("only the script of a disc needs options") {
            discInputArguments(Path.of("/movies/A.mkv")) shouldBe emptyList()
            discInputArguments(Path.of("/tmp/a.ffconcat")).take(2) shouldBe listOf("-f", "concat")
            Path.of("/movies/A/BDMV").discType shouldBe DiscType.BLU_RAY
            Path.of("/").discType shouldBe null
        }
    })
