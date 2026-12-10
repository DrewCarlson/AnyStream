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
package anystream.service.stream

import java.io.IOException
import java.io.OutputStream
import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.channels.Channels
import java.nio.channels.FileChannel
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import kotlin.io.path.readBytes

private const val BOX_HEADER_SIZE = 8

/** Boxes that only contain others. */
private val CONTAINERS = setOf("moov", "trak", "mdia", "minf", "stbl", "mvex", "moof", "traf")

/** The size of what comes before the configuration of the codec in the description of a track. */
private const val VIDEO_ENTRY_SIZE = 78
private const val AUDIO_ENTRY_SIZE = 28

/** Flags of tfhd and trun boxes. */
private const val DEFAULT_SIZE = 0x10
private const val BASE_IS_FRAGMENT = 0x20000
private const val HAS_OFFSET = 0x1
private const val HAS_FIRST_FLAGS = 0x4
private const val HAS_SIZES = 0x200

/** Only one track is needed of each. */
internal enum class TrackKind(
    val handler: String,
) {
    VIDEO("vide"),
    AUDIO("soun"),
}

/**
 * The start of an mp4 stream whose segments contain a video and an audio track. DASH needs them apart, so that every
 * player gets the same segments of the encoder.
 */
internal class Mp4Header(
    private val content: ByteArray,
) {
    private val boxes = readBoxes(ByteBuffer.wrap(content))
    private val tracks = boxes
        .find { it.type == "moov" }
        ?.children
        .orEmpty()
        .filter { it.type == "trak" }

    private fun findTrack(kind: TrackKind): Box? = tracks.find { it.child("mdia")?.child("hdlr")?.readType(8) == kind.handler }

    fun findTrackId(kind: TrackKind): Int? = findTrack(kind)?.trackId

    /** The header for segments that only have the track of [kind], null when there is none. */
    fun keepTrack(kind: TrackKind): ByteArray? {
        val id = findTrackId(kind) ?: return null
        return boxes.fold(byteArrayOf()) { header, box ->
            header + box.copyWithout { (it.type == "trak" && it.trackId != id) || (it.type == "trex" && it.content.getInt(4) != id) }
        }
    }

    /** The name of the codec as in RFC 6381, null when it isn't known. */
    fun findCodec(kind: TrackKind): String? {
        val descriptions = findTrack(kind)
            ?.child("mdia")
            ?.child("minf")
            ?.child("stbl")
            ?.child("stsd")
            ?.content ?: return null
        val entry = readBoxes(descriptions.sliceFrom(8)).firstOrNull() ?: return null
        val start = if (kind == TrackKind.VIDEO) VIDEO_ENTRY_SIZE else AUDIO_ENTRY_SIZE
        return describeCodec(entry.type, readBoxes(entry.content.sliceFrom(start)))
    }

    private val Box.trackId: Int?
        get() = child("tkhd")?.content?.run { getInt(if (get(0).toInt() == 1) 20 else 12) }
}

/** @throws IOException when it is no header. */
internal fun readMp4Header(file: Path): Mp4Header =
    try {
        Mp4Header(file.readBytes())
    } catch (e: RuntimeException) {
        throw IOException("Unreadable mp4 header", e)
    }

/** The part of an mp4 segment that belongs to one track. */
class SegmentTrack internal constructor(
    private val file: Path,
    private val parts: List<Part>,
) {
    /** A fragment: its new header, followed by [ranges] of the file. */
    internal class Part(
        val header: ByteArray,
        val ranges: List<LongRange>,
    ) {
        val size: Long get() = header.size + ranges.sumOf { it.last - it.first + 1 }
    }

    val size: Long = parts.sumOf(Part::size)

    fun writeTo(output: OutputStream) {
        val target = Channels.newChannel(output)
        FileChannel.open(file, READ).use { input ->
            parts.forEach { part ->
                output.write(part.header)
                part.ranges.forEach { range ->
                    var position = range.first
                    while (position <= range.last) {
                        val count = input.transferTo(position, range.last + 1 - position, target)
                        if (count <= 0) throw IOException("Incomplete mp4 segment")
                        position += count
                    }
                }
            }
        }
    }
}

/**
 * Find [trackId] in the segment at [file], without reading the media. Fragments that have nothing of it are left out.
 *
 * @throws IOException when it is no complete mp4 segment.
 */
internal fun readSegmentTrack(
    file: Path,
    trackId: Int,
): SegmentTrack =
    FileChannel.open(file, READ).use { input ->
        val parts = mutableListOf<SegmentTrack.Part>()
        var position = 0L
        while (position < input.size()) {
            val start = input.readFully(position, minOf(2L * BOX_HEADER_SIZE, input.size() - position).toInt())
            val size = when (val size = start.getInt(0).toUInt().toLong()) {
                0L -> input.size() - position
                1L -> start.getLong(BOX_HEADER_SIZE)
                else -> size
            }
            if (size < BOX_HEADER_SIZE || position + size > input.size()) throw IOException("Incomplete mp4 segment")
            if (start.readType(4) == "moof") {
                try {
                    val fragment = readBoxes(input.readFully(position, Math.toIntExact(size))).single()
                    fragment.keepTrack(trackId, position)?.let(parts::add)
                } catch (e: RuntimeException) {
                    throw IOException("Unreadable mp4 segment", e)
                }
            }
            position += size
        }
        SegmentTrack(file, parts)
    }

/** @param position of this fragment in the file, which all offsets are relative to. */
private fun Box.keepTrack(
    trackId: Int,
    position: Long,
): SegmentTrack.Part? {
    fun Box.isOther() = type == "traf" && child("tfhd")?.content?.getInt(4) != trackId
    if (children.all { it.type != "traf" || it.isOther() }) return null
    val header = copyWithout { it.isOther() }
    val ranges = mutableListOf<LongRange>()
    var mediaSize = 0L
    readBoxes(ByteBuffer.wrap(header)).single().children.filter { it.type == "traf" }.forEach { track ->
        val settings = checkNotNull(track.child("tfhd")).content
        check(settings.getInt(0) and BASE_IS_FRAGMENT != 0) { "The media is not relative to the fragment" }
        track.children.filter { it.type == "trun" }.forEach { run ->
            check(run.content.getInt(0) and HAS_OFFSET != 0) { "The position of the media is missing" }
            val start = position + run.content.getInt(8)
            val size = run.findMediaSize(settings)
            // The media of all runs follows this header and the one of its box.
            run.content.putInt(8, Math.toIntExact(header.size + BOX_HEADER_SIZE + mediaSize))
            if (size > 0) ranges += start..<start + size
            mediaSize += size
        }
    }
    val mediaHeader = ByteBuffer.allocate(BOX_HEADER_SIZE).putInt(Math.toIntExact(mediaSize + BOX_HEADER_SIZE)).put("mdat".toByteArray())
    return SegmentTrack.Part(header + mediaHeader.array(), ranges)
}

/** Of all samples in this trun box, whose defaults are in the [settings] of the track. */
private fun Box.findMediaSize(settings: ByteBuffer): Long {
    val flags = content.getInt(0)
    val count = content.getInt(4)
    if (flags and HAS_SIZES == 0) {
        val settingsFlags = settings.getInt(0)
        check(settingsFlags and DEFAULT_SIZE != 0) { "The size of the samples is missing" }
        // The index of the description and the duration come before it, if they are there.
        val offset = 8 + 4 * listOf(0x2, 0x8).count { settingsFlags and it != 0 }
        return settings.getInt(offset).toLong() * count
    }
    val valuesPerSample = Integer.bitCount(flags and 0xF00)
    // The duration is the only value that can be before the size.
    val sizeIndex = Integer.bitCount(flags and 0x100)
    val firstSample = 12 + if (flags and HAS_FIRST_FLAGS != 0) 4 else 0
    return (0..<count).sumOf { content.getInt(firstSample + 4 * (it * valuesPerSample + sizeIndex)).toUInt().toLong() }
}

private fun FileChannel.readFully(
    position: Long,
    size: Int,
): ByteBuffer {
    val buffer = ByteBuffer.allocate(size)
    while (buffer.hasRemaining()) {
        if (read(buffer, position + buffer.position()) < 0) throw IOException("Incomplete mp4 segment")
    }
    return buffer.flip()
}

private class Box(
    val type: String,
    /** With its size and type. */
    val bytes: ByteBuffer,
) {
    /** Absolute positions start after the type. */
    val content: ByteBuffer = bytes.sliceFrom(BOX_HEADER_SIZE)

    val children: List<Box> by lazy { if (type in CONTAINERS) readBoxes(content) else emptyList() }

    fun child(type: String): Box? = children.find { it.type == type }

    fun readType(position: Int): String = content.readType(position)

    fun copyWithout(isRemoved: (Box) -> Boolean): ByteArray {
        if (children.isEmpty()) return ByteArray(bytes.limit()).also { bytes.get(0, it) }
        val kept = children.filterNot(isRemoved).fold(byteArrayOf()) { all, child -> all + child.copyWithout(isRemoved) }
        return ByteBuffer
            .allocate(BOX_HEADER_SIZE + kept.size)
            .putInt(BOX_HEADER_SIZE + kept.size)
            .put(type.toByteArray(Charsets.ISO_8859_1))
            .put(kept)
            .array()
    }
}

private fun readBoxes(buffer: ByteBuffer): List<Box> {
    val boxes = mutableListOf<Box>()
    var position = 0
    while (position + BOX_HEADER_SIZE <= buffer.limit()) {
        val size = buffer.getInt(position)
        if (size < BOX_HEADER_SIZE) throw BufferUnderflowException()
        boxes += Box(buffer.readType(position + 4), buffer.slice(position, size))
        position += size
    }
    return boxes
}

private fun ByteBuffer.sliceFrom(position: Int): ByteBuffer = slice(position, limit() - position)

private fun ByteBuffer.readType(position: Int): String = ByteArray(4).also { get(position, it) }.toString(Charsets.ISO_8859_1)

/** @param details the boxes in the description of the track, one of them has the configuration of the codec. */
private fun describeCodec(
    type: String,
    details: List<Box>,
): String? {
    fun find(name: String) = details.find { it.type == name }?.content
    return when (type) {
        "avc1", "avc3" -> find("avcC")?.run { "$type.%02x%02x%02x".format(byte(1), byte(2), byte(3)) }
        "hvc1", "hev1" -> find("hvcC")?.let { describeHevc(type, it) }
        "av01" -> find("av1C")?.let(::describeAv1)
        "vp09" -> find("vpcC")?.run { "vp09.%02d.%02d.%02d".format(byte(4), byte(5), byte(6) shr 4) }
        "mp4a" -> find("esds")?.let(::findAacType)?.let { "mp4a.40.$it" }
        "ac-3", "ec-3" -> type
        "Opus" -> "opus"
        else -> null
    }
}

private fun ByteBuffer.byte(position: Int): Int = get(position).toInt() and 0xFF

private fun describeHevc(
    type: String,
    config: ByteBuffer,
): String {
    val space = listOf("", "A", "B", "C")[config.byte(1) shr 6]
    val tier = if (config.byte(1) and 0x20 == 0) "L" else "H"
    val compatibility = Integer.toHexString(Integer.reverse(config.getInt(2))).uppercase()
    val constraints = (6..11).map(config::byte).dropLastWhile { it == 0 }
    return listOf("$type.$space${config.byte(1) and 0x1F}", compatibility, "$tier${config.byte(12)}")
        .plus(constraints.map { "%X".format(it) })
        .joinToString(".")
}

private fun describeAv1(config: ByteBuffer): String {
    val profile = config.byte(1) shr 5
    val flags = config.byte(2)
    val tier = if (flags and 0x80 == 0) "M" else "H"
    val bitDepth = if (flags and 0x40 == 0) {
        8
    } else if (flags and 0x20 == 0) {
        10
    } else {
        12
    }
    return "av01.%d.%02d%s.%02d".format(profile, config.byte(1) and 0x1F, tier, bitDepth)
}

/** The type of the audio is at the start of the innermost of the descriptors. */
private fun findAacType(descriptors: ByteBuffer): Int? {
    var position = 4
    while (position < descriptors.limit()) {
        val tag = descriptors.byte(position++)
        // The size has up to four bytes, all but the last one are marked.
        do {
            val size = descriptors.byte(position++)
        } while (size and 0x80 != 0)
        when (tag) {
            0x03 -> position += 3
            0x04 -> position += 13
            0x05 -> return (descriptors.byte(position) shr 3).takeIf { it != 31 }
            else -> return null
        }
    }
    return null
}
