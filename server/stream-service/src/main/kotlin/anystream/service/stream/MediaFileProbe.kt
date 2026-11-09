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

import anystream.di.ServerScope
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import com.github.kokorin.jaffree.ffprobe.FFprobeResult
import com.github.kokorin.jaffree.ffprobe.Stream
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.runInterruptible
import org.slf4j.LoggerFactory
import java.nio.file.Path
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds

private val PICTURE_CODECS = setOf("mjpeg", "png", "gif", "bmp", "webp")

/** Containers with an index that ffprobe can use to jump between keyframes. */
private val INDEXED_CONTAINERS = setOf("matroska", "webm", "mov", "mp4")

/** The streams of a media file that are used for playback. */
data class MediaInfo(
    val formats: Set<String>,
    val runtime: Duration,
    val video: VideoTrack?,
    val audio: AudioTrack?,
) {
    /** Without an index, seeking isn't accurate enough to copy video. */
    val hasIndex: Boolean = formats.any(INDEXED_CONTAINERS::contains)

    data class VideoTrack(
        val index: Int,
        val codec: String,
        val pixelFormat: String?,
        val width: Int?,
        val height: Int?,
        val hasBFrames: Boolean,
        /** When the first frame is shown, relative to the start of the file. */
        val start: Duration = ZERO,
        val duration: Duration? = null,
    )

    data class AudioTrack(
        val index: Int,
        val codec: String,
    )
}

@SingleIn(ServerScope::class)
@Inject
class MediaFileProbe(
    private val ffprobe: () -> FFprobe,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Returns null when the file can't be read or has no playable streams. */
    suspend fun probeFile(path: Path): MediaInfo? {
        return try {
            runInterruptible(IO) {
                ffprobe()
                    .setLogLevel(LogLevel.QUIET)
                    .setInput(path)
                    .setShowFormat(true)
                    .setShowStreams(true)
                    .execute()
            }.toMediaInfo()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to analyze media file: ${path.fileName}", e)
            null
        }
    }

    /**
     * Find a keyframe near every [interval] by seeking, without reading the whole file.
     * Returns null when the container has no reliable index.
     */
    suspend fun findKeyframes(
        path: Path,
        info: MediaInfo,
        interval: Duration,
    ): List<Duration>? {
        val video = info.video ?: return null
        if (!info.hasIndex) return null
        val intervals = generateSequence(ZERO) { it + interval }
            .takeWhile { it < info.runtime }
            .joinToString(",") { "${it.inWholeSeconds}%+#1" }
        return try {
            val result = runInterruptible(IO) {
                ffprobe()
                    .setLogLevel(LogLevel.QUIET)
                    .setInput(path)
                    .setSelectStreams(video.index.toString())
                    .setReadIntervals(intervals)
                    .setShowEntries("packet=pts_time,flags:format=start_time")
                    .execute()
            }
            val fileStart = result.format?.startTime?.toDouble() ?: 0.0
            result.packets
                .filter { it.flags.orEmpty().startsWith("K") }
                .mapNotNull { it.ptsTime }
                .map { (it - fileStart).coerceAtLeast(0.0).seconds }
                .distinct()
                .sorted()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to find keyframes: ${path.fileName}", e)
            null
        }
    }

    private fun FFprobeResult.toMediaInfo(): MediaInfo? {
        val fileStart = format.startTime?.toDouble() ?: 0.0
        val videoStreams = streams.filter { it.codecType == StreamType.VIDEO && it.disposition?.attachedPic != true }
        val video = videoStreams.filterNot { it.codecName in PICTURE_CODECS }.preferDefault()
            ?: videoStreams.preferDefault()
        val audio = streams.filter { it.codecType == StreamType.AUDIO && it.codecName != null }.preferDefault()
        if (video == null && audio == null) return null
        return MediaInfo(
            formats = format.formatName
                .orEmpty()
                .split(",")
                .toSet(),
            runtime = (format.duration ?: return null).toDouble().seconds,
            video = video?.run {
                MediaInfo.VideoTrack(
                    index = index,
                    codec = codecName.orEmpty(),
                    pixelFormat = pixFmt,
                    width = width,
                    height = height,
                    hasBFrames = (hasBFrames() ?: 0) > 0,
                    start = ((startTime?.toDouble() ?: fileStart) - fileStart).coerceAtLeast(0.0).seconds,
                    duration = duration?.toDouble()?.seconds,
                )
            },
            audio = audio?.run { MediaInfo.AudioTrack(index, codecName) },
        )
    }

    private fun List<Stream>.preferDefault(): Stream? = firstOrNull { it.disposition?.default == true } ?: firstOrNull()
}
