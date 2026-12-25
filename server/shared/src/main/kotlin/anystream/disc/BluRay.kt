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

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.fileSize
import kotlin.io.path.inputStream
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private val PLAYLIST = Regex("""\d{5}\.MPLS""")
private val CLIP = Regex("""\d{5}""")
private val LANGUAGE = Regex("""[a-z]{3}""")
private const val MAX_PLAYLIST_SIZE = 4L * 1024 * 1024
private const val CLOCK = 45_000.0

/** A time code of four bytes, then a packet of MPEG-TS. */
private const val PACKET = 192
private const val SYNC_BYTE = 0x47
private const val PROGRAM_PID = 0x100

/** The streams are listed at the start of a clip. */
private const val HEADER_SIZE = 2048 * PACKET

/** TrueHD, which FFmpeg reads as two streams together with the AC-3 for older devices. */
private const val TRUE_HD = 0x83
private val MAX_LOGO_LENGTH = 2.minutes

/** A clip, or the part of it that belongs to the film. */
private class PlayItem(
    val clip: String,
    val start: Duration,
    val end: Duration,
    /** The languages by the id of the stream, null for streams without one. */
    val streams: Map<Int, String?>,
) {
    val duration = end - start
}

private class Playlist(
    val items: List<PlayItem>,
    /** The index of the item, and the time in its clip. */
    val marks: List<Pair<Int, Duration>>,
) {
    /** Some repeat the same clip for hours. */
    val length = items
        .distinctBy { Triple(it.clip, it.start, it.end) }
        .fold(ZERO) { sum, item -> sum + item.duration }
}

/** Finds the longest playlist of a Blu-ray. */
internal fun readBluRay(folder: Path): DiscTitle {
    val folders = folder.children()
    val clips = folders["STREAM"]?.children().orEmpty()
    val playlist = folders["PLAYLIST"]
        ?.children()
        .orEmpty()
        .filterKeys(PLAYLIST::matches)
        .toSortedMap()
        .values
        .mapNotNull(::readPlaylist)
        .filter { playlist -> playlist.items.all { "${it.clip}.M2TS" in clips } }
        .maxByOrNull { it.length }
        ?: throw DiscException("Couldn't find a movie on the Blu-ray, or its files are incomplete")
    // FFmpeg takes the streams of the first clip for those of all, a logo in front of the film often has less.
    val main = playlist.items.maxBy { it.duration }
    val skipped = playlist.items.indexOfFirst { it.duration >= MAX_LOGO_LENGTH || it.streams.keys == main.streams.keys }
    val items = playlist.items.drop(skipped)
    val files = items.map { clips.getValue("${it.clip}.M2TS") }
    val header = files.first().inputStream().use { it.readNBytes(HEADER_SIZE) }
    if (isEncrypted(header)) throw DiscException(ENCRYPTED)
    val starts = items.runningFold(ZERO) { sum, item -> sum + item.duration }
    val script = buildString {
        appendLine("ffconcat version 1.0")
        items.zip(files).forEach { (item, file) ->
            appendLine("file ${quote(file.toString())}")
            appendLine("inpoint ${item.start.toScriptTime()}")
            appendLine("outpoint ${item.end.toScriptTime()}")
            appendLine("duration ${item.duration.toScriptTime()}")
        }
        val chapters = playlist.marks
            .mapNotNull { (index, time) ->
                val item = playlist.items.getOrNull(index)?.takeIf { index >= skipped } ?: return@mapNotNull null
                (starts[index - skipped] + (time - item.start)).takeIf { time in item.start..<item.end }
            }.distinct()
            .sorted()
        appendChapters(chapters, starts.last())
    }
    return DiscTitle(
        script = script,
        duration = starts.last(),
        sizeBytes = files.distinct().sumOf { it.fileSize() },
        languages = readStreamIds(header)
            .mapIndexedNotNull { index, id -> items.first().streams[id]?.let { index to it } }
            .toMap(),
    )
}

/** Null for a damaged file, others can still have the film. */
private fun readPlaylist(file: Path): Playlist? =
    try {
        if (file.fileSize() > MAX_PLAYLIST_SIZE) null else parsePlaylist(ByteBuffer.wrap(Files.readAllBytes(file)))
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: IOException) {
        null
    }

private fun parsePlaylist(data: ByteBuffer): Playlist? {
    if (data.getString(0, 4) != "MPLS") return null
    val list = data.getInt(8)
    var offset = list + 10
    val items = List(data.getUShort(list + 6)) {
        val item = offset
        offset += 2 + data.getUShort(item)
        parseItem(data, item) ?: return null
    }
    if (items.isEmpty()) return null
    val markTable = data.getInt(12)
    val markCount = if (markTable == 0) 0 else data.getUShort(markTable + 4)
    val marks = (0 until markCount)
        .map { markTable + 6 + it * 14 }
        .filter { data.getUByte(it + 1) == 1 }
        .map { data.getUShort(it + 2) to data.getTime(it + 4) }
    return Playlist(items, marks)
}

private fun parseItem(
    data: ByteBuffer,
    item: Int,
): PlayItem? {
    val clip = data.getString(item + 2, 5)
    val start = data.getTime(item + 14)
    val end = data.getTime(item + 18)
    if (!CLIP.matches(clip) || start >= end) return null
    val hasAngles = data.getUShort(item + 11) and 0x10 != 0
    // The clips of other angles come before the streams, only the first angle is played.
    val streams = if (hasAngles) item + 36 + (data.getUByte(item + 34) - 1).coerceAtLeast(0) * 10 else item + 34
    return PlayItem(clip, start, end, parseStreams(data, streams))
}

private fun parseStreams(
    data: ByteBuffer,
    table: Int,
): Map<Int, String?> {
    // Video, audio and subtitles, there are menus and pictures in pictures behind them.
    val count = (4 until 7).sumOf { data.getUByte(table + it) }
    var offset = table + 16
    val streams = mutableMapOf<Int, String?>()
    val end = table + 2 + data.getUShort(table)
    repeat(count) {
        if (offset >= end) return streams
        val id = when (data.getUByte(offset + 1)) {
            1 -> data.getUShort(offset + 2)
            2 -> data.getUShort(offset + 4)
            else -> data.getUShort(offset + 3)
        }
        val attributes = offset + 1 + data.getUByte(offset)
        val language = when (data.getUByte(attributes + 1)) {
            0x90 -> data.getString(attributes + 2, 3)
            0x03, 0x04, in 0x80..0x86, 0xA1, 0xA2 -> data.getString(attributes + 3, 3)
            else -> null
        }
        streams.putIfAbsent(id, language?.takeIf(LANGUAGE::matches))
        offset = attributes + 1 + data.getUByte(attributes)
    }
    return streams
}

private fun ByteBuffer.getTime(index: Int): Duration = (getUInt(index) / CLOCK).seconds

/** Only the first packet of 32 can be read without a key. */
private fun isEncrypted(header: ByteArray): Boolean = header.isPacket(0) && header.size >= 2 * PACKET && !header.isPacket(1)

private fun ByteArray.isPacket(index: Int): Boolean = getOrNull(index * PACKET + 4)?.toInt() == SYNC_BYTE

/** The ids of the streams in the order of FFmpeg, empty when they aren't found. */
private fun readStreamIds(header: ByteArray): List<Int> {
    val section = mutableListOf<Byte>()
    for (index in 0 until header.size / PACKET) {
        if (!header.isPacket(index)) return emptyList()
        val packet = ByteBuffer.wrap(header, index * PACKET + 4, PACKET - 4).slice()
        if (packet.getUShort(1) and 0x1FFF != PROGRAM_PID) continue
        val isStart = packet.getUByte(1) and 0x40 != 0
        val control = packet.getUByte(3) shr 4 and 3
        if (control and 1 == 0 || (!isStart && section.isEmpty())) continue
        var payload = if (control == 3) 5 + packet.getUByte(4) else 4
        if (isStart) {
            // The end of an incomplete section can be in front of it.
            section.clear()
            if (payload < packet.limit()) payload += 1 + packet.getUByte(payload)
        }
        for (position in payload until packet.limit()) section += packet.get(position)
        val table = ByteBuffer.wrap(section.toByteArray())
        if (table.limit() < 3) continue
        val length = 3 + (table.getUShort(1) and 0x0FFF)
        if (table.limit() < length) continue
        // The last four bytes are a checksum.
        return parseProgram(table, length - 4)
    }
    return emptyList()
}

private fun parseProgram(
    table: ByteBuffer,
    end: Int,
): List<Int> =
    buildList {
        var offset = 12 + (table.getUShort(10) and 0x0FFF)
        while (offset + 5 <= end) {
            val id = table.getUShort(offset + 1) and 0x1FFF
            repeat(if (table.getUByte(offset) == TRUE_HD) 2 else 1) { add(id) }
            offset += 5 + (table.getUShort(offset + 3) and 0x0FFF)
        }
    }
