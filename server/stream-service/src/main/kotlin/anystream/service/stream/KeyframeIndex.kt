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

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Path

/** Larger ones don't exist, only broken sizes. */
private const val MAX_INDEX_SIZE = 64L * 1024 * 1024

/** The parts before the video, there are only a few. */
private const val MAX_TOP_LEVEL_PARTS = 1_000

/**
 * The times of the keyframes in seconds from the index of an mkv, webm, mp4 or mov file, sorted. ffprobe can't show it and
 * would have to read at every single one of them, which takes many seconds on a hard drive.
 *
 * Null when the file has no such index or a kind that isn't known here.
 */
internal fun readKeyframeIndex(
    file: Path,
    formats: Set<String>,
    streamIndex: Int,
): List<Double>? =
    try {
        FileChannel
            .open(file)
            .use { channel ->
                when {
                    "matroska" in formats -> MatroskaIndex(channel).readKeyframes(streamIndex)
                    "mp4" in formats -> Mp4Index(channel).readKeyframes(streamIndex)
                    else -> null
                }
            }?.distinct()
            ?.sorted()
            ?.ifEmpty { null }
    } catch (_: BufferUnderflowException) {
        // The file is damaged, or something else than it seems to be.
        null
    } catch (_: IndexOutOfBoundsException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

private fun FileChannel.read(
    position: Long,
    size: Long,
): ByteBuffer {
    require(size in 0..MAX_INDEX_SIZE && position >= 0)
    val buffer = ByteBuffer.allocate(size.toInt())
    while (buffer.hasRemaining()) {
        if (read(buffer, position + buffer.position()) < 0) throw BufferUnderflowException()
    }
    return buffer.flip()
}

/** The next [size] bytes, which are skipped in this buffer. */
private fun ByteBuffer.take(size: Long): ByteBuffer {
    if (size !in 0..remaining()) throw BufferUnderflowException()
    return slice(position(), size.toInt()).also { position(position() + size.toInt()) }
}

private class MatroskaIndex(
    private val channel: FileChannel,
) {
    private class Element(
        val id: Long,
        val start: Long,
        /** Null when it isn't known, while a file is recorded. */
        val size: Long?,
    )

    fun readKeyframes(streamIndex: Int): List<Double>? {
        val header = readElement(0)
        if (header.id != EBML) return null
        val segment = readElement(header.start + (header.size ?: return null))
        if (segment.id != SEGMENT) return null

        val parts = mutableMapOf<Long, ByteBuffer>()
        val found = mutableMapOf<Long, Long>()
        var position = segment.start
        val end = segment.size?.let { segment.start + it } ?: channel.size()
        for (count in 1..MAX_TOP_LEVEL_PARTS) {
            if (position >= minOf(end, channel.size())) break
            val element = readElement(position)
            // Everything else comes after all of the video.
            if (element.id == CLUSTER) break
            val size = element.size ?: return null
            if (element.id == SEEK_HEAD) {
                findPositions(channel.read(element.start, size)).forEach { (id, offset) -> found[id] = segment.start + offset }
            } else if (element.id in NEEDED) {
                parts[element.id] = channel.read(element.start, size)
            }
            position = element.start + size
        }
        (NEEDED - parts.keys).forEach { id ->
            val element = readElement(found[id] ?: return@forEach)
            if (element.id == id && element.size != null) parts[id] = channel.read(element.start, element.size)
        }

        var scale = DEFAULT_TIMESTAMP_SCALE
        (parts[INFO] ?: return null).forEachElement { id, data -> if (id == TIMESTAMP_SCALE) scale = data.readNumber() }
        val track = findTrack(parts[TRACKS] ?: return null, streamIndex) ?: return null
        return readCues(parts[CUES] ?: return null, track).map { it * scale / 1e9 }
    }

    private fun findPositions(seekHead: ByteBuffer): Map<Long, Long> =
        buildMap {
            seekHead.forEachElement { entry, data ->
                if (entry != SEEK) return@forEachElement
                var id = 0L
                var position: Long? = null
                data.forEachElement { field, value ->
                    if (field == SEEK_ID) id = value.readNumber()
                    if (field == SEEK_POSITION) position = value.readNumber()
                }
                position?.let { put(id, it) }
            }
        }

    /** The number of a video track, counted like ffmpeg does. */
    private fun findTrack(
        tracks: ByteBuffer,
        streamIndex: Int,
    ): Long? {
        val streams = mutableListOf<Pair<Long, Long>>()
        tracks.forEachElement { entry, data ->
            if (entry != TRACK_ENTRY) return@forEachElement
            var number = 0L
            var type = 0L
            data.forEachElement { field, value ->
                if (field == TRACK_NUMBER) number = value.readNumber()
                if (field == TRACK_TYPE) type = value.readNumber()
            }
            if (type in STREAM_TYPES) streams += number to type
        }
        return streams.getOrNull(streamIndex)?.takeIf { (_, type) -> type == VIDEO }?.first
    }

    private fun readCues(
        cues: ByteBuffer,
        track: Long,
    ): List<Long> =
        buildList {
            cues.forEachElement { point, data ->
                if (point != CUE_POINT) return@forEachElement
                var time: Long? = null
                var hasTrack = false
                data.forEachElement { field, value ->
                    if (field == CUE_TIME) time = value.readNumber()
                    if (field == CUE_TRACK_POSITIONS) {
                        value.forEachElement { id, number -> if (id == CUE_TRACK && number.readNumber() == track) hasTrack = true }
                    }
                }
                if (hasTrack) time?.let(::add)
            }
        }

    private fun readElement(position: Long): Element {
        val buffer = channel.read(position, minOf(MAX_HEADER_SIZE, channel.size() - position))
        val id = buffer.readId()
        val size = buffer.readSize()
        return Element(id, position + buffer.position(), size)
    }

    private inline fun ByteBuffer.forEachElement(action: (id: Long, data: ByteBuffer) -> Unit) {
        while (hasRemaining()) {
            val id = readId()
            action(id, take(readSize() ?: throw BufferUnderflowException()))
        }
    }

    /** The ones before the first set bit tell how many bytes follow. */
    private fun ByteBuffer.readId(): Long {
        val first = get().toLong() and 0xFF
        return readRest(first, first.countFollowing())
    }

    private fun ByteBuffer.readSize(): Long? {
        val first = get().toLong() and 0xFF
        val following = first.countFollowing()
        val size = readRest(first and (0x7FL shr following), following)
        val unknown = (1L shl 7 * (following + 1)) - 1
        return size.takeIf { it != unknown }
    }

    private fun Long.countFollowing(): Int {
        require(this != 0L)
        return countLeadingZeroBits() - 56
    }

    private fun ByteBuffer.readRest(
        first: Long,
        count: Int,
    ): Long = (0..<count).fold(first) { value, _ -> value shl 8 or (get().toLong() and 0xFF) }

    private fun ByteBuffer.readNumber(): Long = readRest(0, remaining().also { require(it <= 8) })

    private companion object {
        const val MAX_HEADER_SIZE = 12L
        const val DEFAULT_TIMESTAMP_SCALE = 1_000_000L

        const val EBML = 0x1A45DFA3L
        const val SEGMENT = 0x18538067L
        const val CLUSTER = 0x1F43B675L
        const val SEEK_HEAD = 0x114D9B74L
        const val SEEK = 0x4DBBL
        const val SEEK_ID = 0x53ABL
        const val SEEK_POSITION = 0x53ACL
        const val INFO = 0x1549A966L
        const val TIMESTAMP_SCALE = 0x2AD7B1L
        const val TRACKS = 0x1654AE6BL
        const val TRACK_ENTRY = 0xAEL
        const val TRACK_NUMBER = 0xD7L
        const val TRACK_TYPE = 0x83L
        const val CUES = 0x1C53BB6BL
        const val CUE_POINT = 0xBBL
        const val CUE_TIME = 0xB3L
        const val CUE_TRACK_POSITIONS = 0xB7L
        const val CUE_TRACK = 0xF7L
        val NEEDED = setOf(INFO, TRACKS, CUES)

        const val VIDEO = 1L

        /** Video, audio, subtitles and metadata. */
        val STREAM_TYPES = setOf(VIDEO, 2L, 0x11L, 0x21L)
    }
}

private class Mp4Index(
    private val channel: FileChannel,
) {
    fun readKeyframes(streamIndex: Int): List<Double>? {
        val movie = readMovie() ?: return null
        // The index of fragmented files is spread over all of the file.
        if (movie.children("mvex").isNotEmpty()) return null
        val track = movie.children("trak").getOrNull(streamIndex) ?: return null
        val media = track.child("mdia") ?: return null
        if (media.child("hdlr")?.let { it.getInt(8) } != VIDEO) return null
        val table = media.child("minf")?.child("stbl") ?: return null
        val timescale = media.child("mdhd")?.readTimescale() ?: return null
        val offset = findOffset(track, movie.child("mvhd")?.readTimescale() ?: return null, timescale) ?: return null
        // Other keyframes, after which frames can follow that are shown before them.
        val hasGroups = table.children("sbgp").any { it.getInt(4) in KEYFRAME_GROUPS }
        if (hasGroups || table.child("stps") != null) return null
        // Without it every frame is one.
        val keyframes = table.child("stss")?.readEntries(fields = 1)?.map { (sample) -> sample } ?: return null
        val durations = table.child("stts")?.readEntries(fields = 2) ?: return null
        val shifts = table.child("ctts")?.readEntries(fields = 2).orEmpty()

        val times = SampleValues(durations)
        val delays = SampleValues(shifts)
        return keyframes.map { sample -> (times.sumBefore(sample - 1L) + delays.valueAt(sample - 1L) + offset) / timescale }
    }

    private fun readMovie(): ByteBuffer? {
        var position = 0L
        repeat(MAX_TOP_LEVEL_PARTS) {
            if (position + 8 > channel.size()) return null
            val header = channel.read(position, minOf(16, channel.size() - position))
            val shortSize = header.getInt().toLong() and 0xFFFFFFFFL
            val type = header.getInt()
            val headerSize = if (shortSize == 1L) 16 else 8
            val size = when (shortSize) {
                0L -> channel.size() - position
                1L -> header.getLong()
                else -> shortSize
            }
            require(size >= headerSize)
            if (type == nameOf("moov")) return channel.read(position + headerSize, size - headerSize)
            position += size
        }
        return null
    }

    /** What is added to all times in units of [timescale], null when parts of the video are left out or repeated. */
    private fun findOffset(
        track: ByteBuffer,
        movieTimescale: Long,
        timescale: Long,
    ): Double? {
        val edits = track.child("edts")?.child("elst") ?: return 0.0
        val isLong = edits.get(0).toInt() == 1
        edits.position(4)
        val entries = List(edits.getInt().also { require(it in 0..edits.remaining() / 12) }) {
            val duration = if (isLong) edits.getLong() else edits.getInt().toLong() and 0xFFFFFFFFL
            val start = if (isLong) edits.getLong() else edits.getInt().toLong()
            duration to start.also { edits.getInt() }
        }
        val pauses = entries.takeWhile { (_, start) -> start == -1L }
        val (_, start) = entries.drop(pauses.size).singleOrNull() ?: return if (entries.isEmpty()) 0.0 else null
        return pauses.sumOf { (duration) -> duration }.toDouble() / movieTimescale * timescale - start
    }

    /** Runs of samples with the same value, which have to be asked for in ascending order. */
    private class SampleValues(
        private val runs: List<IntArray>,
    ) {
        private var run = 0
        private var runStart = 0L
        private var sumBeforeRun = 0L

        private fun moveTo(sample: Long) {
            require(sample >= runStart)
            while (run < runs.size && sample >= runStart + runs[run][0]) {
                sumBeforeRun += runs[run][0].toLong() * runs[run][1]
                runStart += runs[run][0]
                run++
            }
        }

        fun sumBefore(sample: Long): Long {
            moveTo(sample)
            return sumBeforeRun + if (run < runs.size) (sample - runStart) * runs[run][1] else 0
        }

        fun valueAt(sample: Long): Int {
            moveTo(sample)
            return if (run < runs.size) runs[run][1] else 0
        }
    }

    /** Of a table that starts with its version and the number of entries. */
    private fun ByteBuffer.readEntries(fields: Int): List<IntArray> {
        position(4)
        val count = getInt().also { require(it in 0..remaining() / (4 * fields)) }
        return List(count) { IntArray(fields) { getInt() } }
    }

    private fun ByteBuffer.readTimescale(): Long {
        val times = if (get(0).toInt() == 1) 16 else 8
        return (getInt(4 + times).toLong() and 0xFFFFFFFFL).also { require(it > 0) }
    }

    private fun ByteBuffer.child(name: String): ByteBuffer? = children(name).firstOrNull()

    private fun ByteBuffer.children(name: String): List<ByteBuffer> =
        buildList {
            val boxes = duplicate().position(0)
            // Some files end with a few empty bytes.
            while (boxes.remaining() >= 8) {
                val size = boxes.getInt().toLong() and 0xFFFFFFFFL
                val type = boxes.getInt()
                if (size == 0L) break
                val content = boxes.take(size - 8)
                if (type == nameOf(name)) add(content)
            }
        }

    private companion object {
        val VIDEO = nameOf("vide")
        val KEYFRAME_GROUPS = setOf(nameOf("rap "), nameOf("sync"))

        fun nameOf(text: String): Int = text.fold(0) { value, char -> value shl 8 or char.code }
    }
}
