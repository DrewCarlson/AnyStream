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

import anystream.util.ignoreFailure
import java.nio.ByteBuffer
import java.nio.channels.SeekableByteChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.Locale
import kotlin.io.path.fileSize
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** The index of a title set, by its name in upper case. */
internal val TITLE_SET = Regex("""VTS_(\d\d)_0\.IFO""")

private const val SECTOR = 2048
private const val MAX_IFO_SIZE = 32L * 1024 * 1024
private const val MAX_VOBS = 9

/** How many sectors are looked at to tell whether a DVD is encrypted. */
private const val ENCRYPTION_SAMPLES = 32
private val MAX_GAP = 500.milliseconds

/** A part of the film in the VOB files, in sectors. */
private class Cell(
    val first: Long,
    val last: Long,
    val duration: Duration,
    /** The timestamps of the first and the last picture, null when they couldn't be read. */
    val times: Pair<Duration, Duration>?,
    val restartsClock: Boolean,
)

/** One way to play a title set, which is a film, an episode or a menu. */
private class ProgramChain(
    val titleSet: String,
    val ifo: ByteBuffer,
    val offset: Int,
) {
    val duration = readTime(ifo, offset + 0x04)
}

/** Finds the longest title of a DVD, and tells FFmpeg which parts of its files to read. */
internal fun readDvd(folder: Path): DiscTitle {
    val files = folder.children()
    val title = files.keys
        .mapNotNull { name -> TITLE_SET.matchEntire(name)?.run { groupValues[1] } }
        .sorted()
        .flatMap { number -> readChains(number, files.getValue("VTS_${number}_0.IFO")) }
        .maxByOrNull { it.duration }
        ?: throw DiscException("Couldn't find a movie on the DVD")
    // A missing one ends the list, the size tells then that something isn't there.
    val vobs = (1..MAX_VOBS).map { files["VTS_${title.titleSet}_$it.VOB"] }.takeWhile { it != null }.filterNotNull()
    if (vobs.any { '|' in it.toString() }) throw DiscException("The folder name of a DVD can't contain the character |")
    return VobReader(vobs).use { reader ->
        val cells = readCells(title, reader)
        if (cells.isEmpty()) throw DiscException("Couldn't find a movie on the DVD")
        if (cells.any { it.last < it.first || it.last * SECTOR >= reader.size }) {
            throw DiscException("Some of the DVD's files are missing or incomplete")
        }
        if (reader.isEncrypted(cells)) throw DiscException(ENCRYPTED)
        DiscTitle(
            script = createScript(title, vobs, cells),
            duration = cells.fold(ZERO) { sum, cell -> sum + cell.duration },
            sizeBytes = cells.sumOf { it.sizeBytes },
        )
    }
}

private val Cell.sizeBytes: Long get() = (last - first + 1) * SECTOR

/** Empty for a damaged file, the others can still have the film. */
private fun readChains(
    titleSet: String,
    file: Path,
): List<ProgramChain> {
    if (file.fileSize() > MAX_IFO_SIZE) return emptyList()
    val ifo = ByteBuffer.wrap(Files.readAllBytes(file))
    return try {
        if (ifo.getString(0, 12) != "DVDVIDEO-VTS") return emptyList()
        val table = Math.multiplyExact(ifo.getInt(0xCC), SECTOR)
        if (table <= 0) return emptyList()
        (0 until ifo.getUShort(table)).map { index ->
            ProgramChain(titleSet, ifo, table + ifo.getInt(table + 8 + index * 8 + 4))
        }
    } catch (_: IndexOutOfBoundsException) {
        emptyList()
    } catch (_: ArithmeticException) {
        emptyList()
    }
}

private fun readCells(
    title: ProgramChain,
    reader: VobReader,
): List<Cell> {
    val ifo = title.ifo
    val table = ifo.getUShort(title.offset + 0xE8)
    if (table == 0) return emptyList()
    return (0 until ifo.getUByte(title.offset + 0x03)).mapNotNull { index ->
        val offset = title.offset + table + index * 24
        val flags = ifo.getUByte(offset)
        // Only the first one of several angles.
        if (flags shr 6 > 1) return@mapNotNull null
        if (flags and 0x04 != 0) throw DiscException("DVDs with several angles or versions of a movie in the same files aren't supported")
        val first = ifo.getUInt(offset + 8)
        val last = ifo.getUInt(offset + 20)
        val length = readTime(ifo, offset + 4)
        val times = reader.readTimes(first, ifo.getUInt(offset + 16))
        // The clock is exact, the time in the index is rounded to a frame and sometimes wrong.
        val measured = times
            ?.let { (start, end) -> end - start }
            ?.takeIf { it > ZERO && (it - length).absoluteValue < length / 10 + 2.seconds }
        Cell(first, last, measured ?: length, times.takeIf { measured != null }, restartsClock = flags and 0x02 != 0)
    }
}

/** Parts that follow each other are read at once, a jump of their timestamps would confuse FFmpeg. */
private fun List<Cell>.groupContinuous(): List<List<Cell>> =
    fold(mutableListOf<MutableList<Cell>>()) { groups, cell ->
        val previous = groups.lastOrNull()?.last()
        val isNext = previous != null && previous.last + 1 == cell.first
        val hasSameClock = if (previous?.times != null && cell.times != null) {
            (cell.times.first - previous.times.second).absoluteValue < MAX_GAP
        } else {
            !cell.restartsClock
        }
        if (isNext && hasSameClock) groups.last().add(cell) else groups.add(mutableListOf(cell))
        groups
    }

private fun createScript(
    title: ProgramChain,
    vobs: List<Path>,
    cells: List<Cell>,
): String =
    buildString {
        appendLine("ffconcat version 1.0")
        appendStreams(title)
        val url = quote("subfile:concat:" + vobs.joinToString("|"))
        for (group in cells.groupContinuous()) {
            appendLine("file $url")
            appendLine("option start ${group.first().first * SECTOR}")
            appendLine("option end ${(group.last().last + 1) * SECTOR}")
            appendLine("duration ${group.fold(ZERO) { sum, cell -> sum + cell.duration }.toScriptTime()}")
        }
        appendChapters(title, cells)
    }

private fun StringBuilder.appendStreams(title: ProgramChain) {
    val ifo = title.ifo
    val isWide = ifo.getUByte(0x200) shr 2 and 3 == 3
    appendStream(0x1E0)
    val audioIds = mutableSetOf<Int>()
    for (index in 0 until minOf(ifo.getUShort(0x202), 8)) {
        val control = ifo.getUByte(title.offset + 0x0C + index * 2)
        if (control and 0x80 == 0) continue
        val attributes = 0x204 + index * 8
        val number = control and 0x07
        val id = when (ifo.getUByte(attributes) shr 5) {
            0 -> 0x80 + number
            2, 3 -> 0x1C0 + number
            4 -> 0xA0 + number
            6 -> 0x88 + number
            else -> continue
        }
        if (!audioIds.add(id)) continue
        appendStream(id)
        appendDescription(
            language = ifo.getLanguage(attributes + 2),
            title = when (ifo.getUByte(attributes + 5)) {
                2 -> "Audio description"
                3, 4 -> "Commentary"
                else -> null
            },
        )
    }
    val palette = readPalette(title)
    val subtitleIds = mutableSetOf<Int>()
    for (index in 0 until minOf(ifo.getUShort(0x254), 32)) {
        val control = ifo.getInt(title.offset + 0x1C + index * 4)
        if (control >= 0) continue
        val id = 0x20 + (control shr (if (isWide) 16 else 24) and 0x1F)
        if (!subtitleIds.add(id)) continue
        val attributes = 0x256 + index * 6
        appendStream(id)
        appendLine("stream_codec dvd_subtitle")
        appendLine("stream_extradata $palette")
        appendDescription(
            language = ifo.getLanguage(attributes + 2),
            title = when (ifo.getUByte(attributes + 5)) {
                5, 6, 7 -> "SDH"
                9 -> "Forced"
                13, 14, 15 -> "Commentary"
                else -> null
            },
        )
    }
}

private fun StringBuilder.appendStream(id: Int) {
    appendLine("stream")
    appendLine("exact_stream_id 0x${id.toString(16)}")
}

private fun StringBuilder.appendDescription(
    language: String?,
    title: String?,
) {
    if (language != null) appendLine("stream_meta language $language")
    if (title != null) appendLine("stream_meta title ${quote(title)}")
}

private fun StringBuilder.appendChapters(
    title: ProgramChain,
    cells: List<Cell>,
) {
    val ifo = title.ifo
    val map = ifo.getUShort(title.offset + 0xE6)
    // With several angles the numbers of the chapters don't fit to what is played.
    if (map == 0 || cells.size != ifo.getUByte(title.offset + 0x03)) return
    val starts = cells.runningFold(ZERO) { sum, cell -> sum + cell.duration }
    val chapters = (0 until ifo.getUByte(title.offset + 0x02))
        .mapNotNull { starts.getOrNull(ifo.getUByte(title.offset + map + it) - 1) }
        .distinct()
        .sorted()
    appendChapters(chapters, starts.last())
}

/** One chapter tells nothing. */
internal fun StringBuilder.appendChapters(
    starts: List<Duration>,
    end: Duration,
) {
    if (starts.size < 2) return
    (starts + end).zipWithNext().forEachIndexed { index, (start, end) ->
        if (start < end) appendLine("chapter ${index + 1} ${start.toScriptTime()} ${end.toScriptTime()}")
    }
}

/** The size and colors of the subtitles as FFmpeg expects them, in hexadecimal. */
private fun readPalette(title: ProgramChain): String {
    val isPal = title.ifo.getUByte(0x200) shr 4 and 3 == 1
    val colors = (0 until 16).joinToString(", ") { index ->
        val offset = title.offset + 0xA4 + index * 4
        val luma = (title.ifo.getUByte(offset + 1) - 16) * 1.164
        val red = title.ifo.getUByte(offset + 2) - 128
        val blue = title.ifo.getUByte(offset + 3) - 128
        listOf(luma + 1.596 * red, luma - 0.813 * red - 0.391 * blue, luma + 2.018 * blue)
            .joinToString("") { "%02x".format(it.roundToInt().coerceIn(0, 255)) }
    }
    return "size: 720x${if (isPal) 576 else 480}\npalette: $colors\n".toByteArray().joinToString("") { "%02x".format(it) }
}

/** Hours, minutes, seconds and frames, two decimal digits each. */
private fun readTime(
    ifo: ByteBuffer,
    offset: Int,
): Duration {
    fun decimal(value: Int) = (value shr 4) * 10 + (value and 0x0F)
    val (hours, minutes, seconds) = List(3) { decimal(ifo.getUByte(offset + it)) }
    val frames = ifo.getUByte(offset + 3)
    val isNtsc = frames shr 6 == 3
    val count = ((hours * 60 + minutes) * 60 + seconds) * (if (isNtsc) 30 else 25) + decimal(frames and 0x3F)
    return (if (isNtsc) count * 1.001 / 30 else count / 25.0).seconds
}

/** Reads the VOB files like one. */
private class VobReader(
    vobs: List<Path>,
) : AutoCloseable {
    private val sizes = vobs.map { it.fileSize() }
    private val channels = mutableListOf<SeekableByteChannel>()
    val size = sizes.sum()

    init {
        try {
            vobs.forEach { channels += Files.newByteChannel(it) }
        } catch (e: Throwable) {
            close()
            throw e
        }
    }

    /** Null when it is behind the end. */
    fun readSector(sector: Long): ByteBuffer? {
        var position = sector * SECTOR
        val index = sizes.indexOfFirst { size ->
            (position < size).also { if (!it) position -= size }
        }
        val channel = channels.getOrNull(index) ?: return null
        val buffer = ByteBuffer.allocate(SECTOR)
        channel.position(position)
        while (buffer.hasRemaining()) if (channel.read(buffer) < 0) return null
        return buffer.flip()
    }

    /** The timestamps where the first and the last group of pictures of a cell start and end. */
    fun readTimes(
        first: Long,
        last: Long,
    ): Pair<Duration, Duration>? {
        val start = readSector(first)?.takeIf { it.getInt(0x26) == 0x1BF } ?: return null
        val end = readSector(last)?.takeIf { it.getInt(0x26) == 0x1BF } ?: return null
        return (start.getUInt(0x39) / 90.0).milliseconds to (end.getUInt(0x3D) / 90.0).milliseconds
    }

    fun isEncrypted(cells: List<Cell>): Boolean {
        val count = cells.sumOf { it.last - it.first + 1 }
        return (0 until ENCRYPTION_SAMPLES).any { sample ->
            var index = count * sample / ENCRYPTION_SAMPLES
            val cell = cells.first { cell ->
                val length = cell.last - cell.first + 1
                (index < length).also { if (!it) index -= length }
            }
            readSector(cell.first + index)?.isScrambled() == true
        }
    }

    /** Whether a sector with sound or pictures has the bits set that players decrypt it for. */
    private fun ByteBuffer.isScrambled(): Boolean {
        val code = getInt(14)
        val hasContent = code == 0x1BD || code in 0x1C0..0x1EF
        return hasContent && getUByte(20) and 0xC0 == 0x80 && getUByte(20) and 0x30 != 0
    }

    override fun close() = channels.forEach { ignoreFailure { it.close() } }
}

internal fun ByteBuffer.getUByte(index: Int): Int = get(index).toInt() and 0xFF

internal fun ByteBuffer.getUShort(index: Int): Int = getShort(index).toInt() and 0xFFFF

internal fun ByteBuffer.getUInt(index: Int): Long = getInt(index).toLong() and 0xFFFFFFFFL

internal fun ByteBuffer.getString(
    index: Int,
    length: Int,
): String = String(ByteArray(length) { get(index + it) }, Charsets.ISO_8859_1)

/** From the two letters that DVDs use to the usual three. */
private fun ByteBuffer.getLanguage(index: Int): String? {
    val code = getString(index, 2).lowercase()
    if (code.any { it !in 'a'..'z' }) return null
    return runCatching { Locale.forLanguageTag(code).isO3Language }.getOrNull()?.ifEmpty { null }
}
