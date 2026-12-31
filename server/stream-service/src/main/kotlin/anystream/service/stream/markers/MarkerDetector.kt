/*
 * AnyStream
 * Copyright (C) 2023 AnyStream Maintainers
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
package anystream.service.stream.markers

import anystream.disc.discInputArguments
import anystream.models.MediaMarker
import anystream.models.MediaMarkerType
import anystream.service.stream.INTERRUPTED_EXIT_CODES
import anystream.service.stream.MediaFileProbe
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.hardware.FramePipeline
import anystream.service.stream.encoding.hardware.HardwareConversions
import anystream.service.stream.isFFmpegAvailable
import anystream.service.stream.probeInBackground
import anystream.service.stream.runInBackground
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.file.Path
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.DurationUnit.SECONDS

private val MAX_INTRO = 2.minutes
private val MAX_CREDITS = 5.minutes

/** Of an episode. What is longer than this belongs to copies of the same one. */
private const val MAX_SHARE = 0.25

/** Intros are looked for in the first part, credits in the last one. They don't overlap in short episodes. */
private const val INTRO_PART = 0.4
private val MAX_INTRO_PART = 10.minutes
private const val CREDITS_PART = 0.4
private val MAX_CREDITS_PART = 7.minutes

/** The share of a film that can be credits, and scenes after them. */
private const val EARLIEST_FILM_CREDITS = 0.8
private val FILM_END = 20.minutes

/** The file can't be analyzed, trying again doesn't help. */
class MarkerException(
    message: String,
) : Exception(message)

/** How the start and the end of an episode sound. */
class EpisodeSound(
    internal val start: IntArray,
    internal val end: IntArray,
    /** Where [end] begins. */
    internal val endOffset: Duration,
) {
    fun toByteArray(): ByteArray {
        val buffer = ByteBuffer.allocate(Long.SIZE_BYTES + (1 + start.size + end.size) * Int.SIZE_BYTES)
        buffer.putLong(endOffset.inWholeMilliseconds).putInt(start.size)
        start.forEach(buffer::putInt)
        end.forEach(buffer::putInt)
        return buffer.array()
    }

    companion object {
        fun fromByteArray(bytes: ByteArray): EpisodeSound {
            val buffer = ByteBuffer.wrap(bytes)
            val endOffset = buffer.getLong().milliseconds
            val start = IntArray(buffer.getInt()) { buffer.getInt() }
            return EpisodeSound(start, IntArray(buffer.remaining() / Int.SIZE_BYTES) { buffer.getInt() }, endOffset)
        }
    }
}

/** Finds what can be skipped in files without named chapters. Problems that have nothing to do with a file are [IOException]s. */
class MarkerDetector(
    private val ffmpeg: Path,
    private val probe: MediaFileProbe,
    private val hardware: HardwareConversions? = null,
) {
    /** Whether ffmpeg and ffprobe can be started, nothing is known about a file otherwise. */
    suspend fun isAvailable(): Boolean = isFFmpegAvailable(ffmpeg)

    /**
     * Listen to the parts of an episode where its intro and credits are.
     *
     * @throws MarkerException when that isn't possible with this file.
     */
    suspend fun listen(file: Path): EpisodeSound {
        val info = probe(file)
        val audio = info.audio ?: throw MarkerException("The file has no audio")
        val endLength = minOf(info.runtime * CREDITS_PART, MAX_CREDITS_PART)
        val endOffset = info.runtime - endLength
        return EpisodeSound(
            start = fingerprint(file, info, audio, ZERO, minOf(info.runtime * INTRO_PART, MAX_INTRO_PART)),
            end = fingerprint(file, info, audio, endOffset, endLength),
            endOffset = endOffset,
        )
    }

    /** The intro and credits that [episode] has in common with [others], which are other episodes of its season. */
    fun compare(
        episode: EpisodeSound,
        others: List<EpisodeSound>,
    ): List<MediaMarker> {
        val limit = (episode.endOffset + frameTime(episode.end.size)) * MAX_SHARE
        val intro = findCommonPart(episode.start, others.map { it.start }, minOf(MAX_INTRO, limit))
        val credits = findCommonPart(episode.end, others.map { it.end }, minOf(MAX_CREDITS, limit))
        return listOfNotNull(
            intro?.toMarker(MediaMarkerType.INTRO, ZERO),
            credits?.toMarker(MediaMarkerType.CREDITS, episode.endOffset),
        )
    }

    private fun Part.toMarker(
        type: MediaMarkerType,
        offset: Duration,
    ) = MediaMarker(type, offset + frameTime(start), offset + frameTime(end))

    /**
     * Look for text on a black background at the end of a film.
     *
     * @throws MarkerException when that isn't possible with this file.
     */
    suspend fun findFilmCredits(file: Path): MediaMarker? {
        val info = probe(file)
        val video = info.video ?: throw MarkerException("The file has no video")
        val offset = maxOf(info.runtime * EARLIEST_FILM_CREDITS, info.runtime - FILM_END)

        suspend fun pictures(pipeline: FramePipeline?) =
            decode(
                file = info.discScript ?: file,
                start = info.start + offset,
                offset = offset,
                length = info.runtime - offset,
                inputOptions = listOf("-threads", "2", "-skip_frame", "nokey") + pipeline?.inputArguments.orEmpty(),
                outputOptions = { reset ->
                    val filters = buildList {
                        if (pipeline?.toneMapped == true) ToneMapper.createHardwareFilter(video.dynamicRange)?.let { add(it) }
                        add(reset)
                        add("fps=1:start_time=0:round=up")
                        addAll(pipeline?.filters.orEmpty())
                        if (pipeline?.scaled != true) add("scale=$PICTURE_WIDTH:$PICTURE_HEIGHT:flags=area")
                        add("format=gray")
                    }
                    listOf("-map", "0:${video.index}", "-vf", filters.joinToString(","), "-f", "rawvideo")
                },
                read = ::readPictures,
            )

        val pipeline = hardware?.planFrames(video, FrameSize(PICTURE_WIDTH, PICTURE_HEIGHT))
        val frames = pipeline?.let {
            try {
                withTimeoutOrNull(FILM_END) { pictures(it) }?.takeIf { frames -> frames.isNotEmpty() }
            } catch (_: MarkerException) {
                null
            }
        } ?: pictures(null)
        val credits = findCredits(frames) ?: return null
        return MediaMarker(MediaMarkerType.CREDITS, offset + credits.start, minOf(offset + credits.endInclusive, info.runtime))
    }

    private suspend fun probe(file: Path): MediaInfo =
        probe.probeInBackground(file, ffmpeg) ?: throw MarkerException("Couldn't read the file")

    private suspend fun fingerprint(
        file: Path,
        info: MediaInfo,
        audio: MediaInfo.AudioTrack,
        offset: Duration,
        length: Duration,
    ): IntArray =
        decode(
            file = info.discScript ?: file,
            start = info.start + offset,
            offset = offset,
            length = length,
            inputOptions = emptyList(),
            outputOptions = { reset ->
                // Silence takes the place of what is missing, otherwise everything after it would be too early.
                val filter = "a$reset,aresample=$SAMPLE_RATE:async=1:first_pts=0"
                listOf("-map", "0:${audio.index}", "-af", filter, "-ac", "1", "-f", "s16le")
            },
            read = ::createFingerprint,
        )

    /**
     * @param start the timestamp at [offset]. Without it ffmpeg starts at the first frame of the streams it uses,
     * and those in recordings can start later than the file.
     */
    private suspend fun <T> decode(
        file: Path,
        start: Duration,
        offset: Duration,
        length: Duration,
        inputOptions: List<String>,
        outputOptions: (resetTimestamps: String) -> List<String>,
        read: (InputStream) -> T,
    ): T {
        val (exitCode, result) = runInBackground(
            listOf(ffmpeg.toString(), "-nostdin", "-loglevel", "quiet", "-copyts") + inputOptions +
                listOf("-ss", offset.toSeconds(), "-t", length.toSeconds()) + discInputArguments(file) + listOf("-i", file.toString()) +
                outputOptions("setpts=PTS-${start.toSeconds()}/TB") + "pipe:1",
            read = read,
        )
        if (exitCode in INTERRUPTED_EXIT_CODES) throw IOException("ffmpeg was ended with exit code $exitCode")
        if (exitCode != 0) throw MarkerException("ffmpeg failed with exit code $exitCode")
        return result
    }

    private fun Duration.toSeconds() = "%.3f".format(Locale.ROOT, toDouble(SECONDS))
}
