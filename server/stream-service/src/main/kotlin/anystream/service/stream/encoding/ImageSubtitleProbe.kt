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
package anystream.service.stream.encoding

import anystream.service.stream.MediaInfo
import anystream.service.stream.setMediaInput
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.ffprobe.FFprobe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val PROBE_TIMEOUT = 5.seconds

private val HD_CANVAS = FrameSize(1920, 1080)
private val PAL_CANVAS = FrameSize(720, 576)
private val NTSC_CANVAS = FrameSize(720, 480)

private const val PGS_COMPOSITION = 0x16
private const val DVB_SYNC = 0x0F
private const val DVB_DISPLAY_DEFINITION = 0x14

private val logger = LoggerFactory.getLogger(ImageSubtitle::class.java)

/**
 * Finds the canvas of the subtitle in [streamIndex]. Containers don't store it, so it is read from the
 * first picture after [position]. Falls back to the usual size of [codec].
 */
internal suspend fun findImageSubtitle(
    ffprobe: () -> FFprobe,
    file: Path,
    info: MediaInfo,
    streamIndex: Int,
    codec: String,
    position: Duration = info.runtime / 3,
): ImageSubtitle {
    val canvas = try {
        // Rare subtitles can be far away.
        withTimeoutOrNull(PROBE_TIMEOUT) { readCanvas(ffprobe, file, info.start + position, streamIndex, codec) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        currentCoroutineContext().ensureActive()
        logger.warn("Failed to read subtitles: ${file.fileName}", e)
        null
    }
    return ImageSubtitle(streamIndex, canvas ?: defaultCanvas(codec, info.video))
}

private suspend fun readCanvas(
    ffprobe: () -> FFprobe,
    file: Path,
    position: Duration,
    streamIndex: Int,
    codec: String,
): FrameSize? {
    val result = runInterruptible(IO) {
        ffprobe()
            .setLogLevel(LogLevel.QUIET)
            .setMediaInput(file)
            .setSelectStreams(streamIndex.toString())
            .setReadIntervals("${position.inWholeSeconds}%+#1")
            .setShowEntries("stream=width,height:packet=data")
            .setShowData(true)
            .execute()
    }
    val stream = result.streams.firstOrNull()
    val width = stream?.width ?: 0
    val height = stream?.height ?: 0
    return if (width > 0 && height > 0) {
        FrameSize(width, height)
    } else {
        result.packets
            .firstOrNull()
            ?.data
            ?.let { parseCanvas(codec, parseHexDump(it)) }
    }
}

/** Lines look like `00000010: 0a01 0002 5803  ....X.`, starting with the offset. */
internal fun parseHexDump(dump: String): ByteArray =
    dump
        .lines()
        .filter { ": " in it }
        .flatMap { line ->
            line
                .substringAfter(": ")
                .substringBefore("  ")
                .filterNot(Char::isWhitespace)
                .chunked(2)
                .map { it.toInt(16).toByte() }
        }.toByteArray()

/** Null when [packet] doesn't tell the size. */
internal fun parseCanvas(
    codec: String,
    packet: ByteArray,
): FrameSize? {
    fun byte(index: Int) = packet[index].toInt() and 0xFF

    fun short(index: Int) = byte(index) shl 8 or byte(index + 1)
    return when (codec) {
        "hdmv_pgs_subtitle" -> {
            if (packet.size < 7 || byte(0) != PGS_COMPOSITION) return null
            FrameSize(short(3), short(5))
        }

        "dvb_subtitle" -> {
            var index = 0
            while (index + 6 <= packet.size && byte(index) == DVB_SYNC) {
                if (byte(index + 1) == DVB_DISPLAY_DEFINITION && index + 11 <= packet.size) {
                    return FrameSize(short(index + 7) + 1, short(index + 9) + 1)
                }
                index += 6 + short(index + 4)
            }
            null
        }

        else -> {
            null
        }
    }?.takeIf { it.width > 0 && it.height > 0 }
}

internal fun defaultCanvas(
    codec: String,
    video: MediaInfo.VideoTrack?,
): FrameSize {
    val width = video?.width ?: 0
    val height = video?.height ?: 0
    return when {
        codec == "hdmv_pgs_subtitle" -> HD_CANVAS
        codec == "dvb_subtitle" -> PAL_CANVAS
        width == 720 && (height == 576 || height == 480) -> FrameSize(width, height)
        video?.frameRate?.roundToInt() in setOf(25, 50) -> PAL_CANVAS
        else -> NTSC_CANVAS
    }
}
