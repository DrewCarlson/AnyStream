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
import anystream.disc.Disc
import anystream.disc.DiscException
import anystream.disc.discInputArguments
import anystream.disc.discType
import anystream.disc.openDisc
import anystream.disc.toDiscException
import anystream.models.DynamicRange
import anystream.models.SubtitleTrack
import anystream.models.normalizeLanguage
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.findImageSubtitle
import anystream.service.stream.subtitle.findEmbeddedSubtitles
import anystream.service.stream.subtitle.streamIndex
import anystream.service.stream.subtitle.toAudioTrack
import com.github.kokorin.jaffree.JaffreeException
import com.github.kokorin.jaffree.LogLevel
import com.github.kokorin.jaffree.StreamType
import com.github.kokorin.jaffree.ffprobe.FFprobe
import com.github.kokorin.jaffree.ffprobe.FFprobeResult
import com.github.kokorin.jaffree.ffprobe.Stream
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.io.IOException
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlin.io.path.extension
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit.SECONDS
import kotlin.time.TimeSource
import anystream.models.AudioTrack as MediaAudioTrack

private val PICTURE_CODECS = setOf("mjpeg", "png", "gif", "bmp", "webp")

/** Those that only contain audio. */
private val AUDIO_CONTAINERS = listOf("mp3", "flac", "ogg", "wav", "aac", "aiff")

/** Containers with an index that ffprobe can use to jump between keyframes. */
private val INDEXED_CONTAINERS = setOf("matroska", "webm", "mov", "mp4")

/** Video that streams contain unchanged in mp4 segments. H.264 rarely is. */
private val FMP4_CODECS = setOf("hevc", "vp9", "av1")

private val INTERLACED_FIELD_ORDERS = setOf("tt", "bb", "tb", "bt")

/** The suffix of pixel formats like yuv420p10le and p010le, those with 8 bits have none. */
private val BIT_DEPTH_SUFFIX = "(\\d+)[lb]e$".toRegex()

/** Written by mkvmerge, older versions add a language. */
private val BITRATE_TAGS = listOf("BPS", "BPS-eng")

/** Files can contain titles of any length, and players get all of them. */
private const val MAX_TITLE_LENGTH = 200

private val TIME_TOLERANCE = 50.milliseconds

/** Where to look for the end of the sound. The last is at least as long as the longest segment, and slow for large files. */
private val AUDIO_TAILS = listOf(3.seconds, 30.seconds)

/** How many keyframes of an index are compared with the file. */
private const val CHECKED_KEYFRAMES = 5

/** Times are rounded to milliseconds, and cuts have to be more accurate than a frame. */
private const val INDEX_TOLERANCE = 0.002

/** The end of damaged files is missing, and some containers tell a wrong runtime. */
private const val MIN_CONVERTED_SHARE = 0.9

/** The last pictures are shown for a moment, and the tracks of a file don't end at the same time. */
private val END_TOLERANCE = 1.seconds

/** Only files without a usable index need longer. A player gets the video in another way then. */
private val SEARCH_TIMEOUT = 10.seconds

/** Each one takes up to some hundred kilobytes. */
private const val MAX_REMEMBERED_FILES = 50

/** A file that is converted needs up to six of them. */
private const val MAX_REMEMBERED_PACKET_LISTS = 200

/** Enough for the keyframes of eight hours. */
private const val MAX_REMEMBERED_PACKETS = 5_000

/** The streams of a media file that are used for playback. */
data class MediaInfo(
    val formats: Set<String>,
    val runtime: Duration,
    val video: VideoTrack?,
    val audio: AudioTrack?,
    /** The timestamp of the first frame, all other times are relative to it. */
    val start: Duration = ZERO,
    /** mp4, mov, mkv, webm, avi, ts, mp3, flac, ogg, wav, aac, aiff, or null for all others. */
    val container: String? = null,
    /** All that can be played, [audio] is one of them. */
    val audioTracks: List<MediaAudioTrack> = emptyList(),
    /** Those inside the file. */
    val subtitleTracks: List<SubtitleTrack> = emptyList(),
    /** Of all streams together, in bits per second like all bitrates here. */
    val bitrate: Long? = null,
    /** In the order of their start. */
    val chapters: List<Chapter> = emptyList(),
    /** What FFmpeg reads instead of the folder of a disc, null for files. */
    val discScript: Path? = null,
) {
    /** Without an index, seeking isn't accurate enough to copy video. */
    val hasIndex: Boolean = formats.any(INDEXED_CONTAINERS::contains)

    /** The position of a subtitle depends on the size of the video. */
    val canBurnSubtitles: Boolean = video?.width != null && video.height != null

    val isSeekAccurate: Boolean = hasIndex && start.absoluteValue <= TIME_TOLERANCE

    data class Chapter(
        val start: Duration,
        val end: Duration,
        val title: String? = null,
    )

    data class VideoTrack(
        val index: Int,
        val codec: String,
        /** As stored, without the [rotation]. */
        val width: Int?,
        val height: Int?,
        val hasBFrames: Boolean,
        /** When the first frame is shown, relative to the start of the file. */
        val start: Duration = ZERO,
        val duration: Duration? = null,
        val profile: String? = null,
        val level: Int? = null,
        val bitDepth: Int? = null,
        val frameRate: Double? = null,
        val codecTag: String? = null,
        val dynamicRange: DynamicRange = DynamicRange.SDR,
        val isInterlaced: Boolean = false,
        /** In degrees, decoders don't apply it. */
        val rotation: Int = 0,
        /** The width of a pixel relative to its height, before the [rotation]. */
        val pixelAspect: Double = 1.0,
        /** Can be too high when the bitrate of an audio track isn't known. */
        val bitrate: Long? = null,
        /** The name that ffmpeg has for how the pixels are stored. */
        val pixelFormat: String? = null,
    )

    data class AudioTrack(
        val index: Int,
        val codec: String,
        /** Among the audio tracks of the file. */
        val position: Int = 0,
        val channels: Int? = null,
        val profile: String? = null,
        /** When the first and last packets are played, only known for AC-3 next to video that can be copied into mp4 segments. */
        val start: Duration? = null,
        val end: Duration? = null,
        val bitrate: Long? = null,
    )
}

/** @param version null when nothing about it can be remembered. */
private data class ProbedFile(
    val path: Path,
    val version: String?,
)

private data class PacketQuery(
    val file: ProbedFile,
    val streamIndex: Int,
    val intervals: String,
    /** Whether ffprobe also reads all other streams. Most files only have an index for the video, which it needs to jump. */
    val readsAll: Boolean = false,
)

private class PacketSearch(
    val packets: Deferred<List<PacketTime>>,
) {
    val startedAt = TimeSource.Monotonic.markNow()
}

/** Much smaller than what ffprobe returns. */
private class PacketTime(
    val time: Float?,
    val isKeyframe: Boolean,
)

@SingleIn(ServerScope::class)
@Inject
class MediaFileProbe(
    private val ffprobe: () -> FFprobe,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    internal var searchTimeout = SEARCH_TIMEOUT

    /** Every start, and most changes during playback, need the same again. */
    private val streamCache = AnalysisCache<ProbedFile, FFprobeResult>(MAX_REMEMBERED_FILES) { it.streams.isNotEmpty() }
    private val packetCache = AnalysisCache<PacketQuery, List<PacketTime>>(MAX_REMEMBERED_PACKET_LISTS) {
        it.size in 1..MAX_REMEMBERED_PACKETS
    }
    private val canvasCache = AnalysisCache<Pair<ProbedFile, Int>, ImageSubtitle>(MAX_REMEMBERED_FILES)
    private val scope = CoroutineScope(SupervisorJob() + IO)

    /** Those that can read a lot. */
    private val searches = ConcurrentHashMap<PacketQuery, PacketSearch>()

    /**
     * Returns null when the file can't be read or has no playable streams.
     *
     * @param path a file, or the folder of a disc.
     * @param chooseAudio the audio track to play, the default of the file when it returns null.
     * @throws DiscException when it is a disc that can't be played.
     */
    suspend fun probeFile(
        path: Path,
        chooseAudio: (List<MediaAudioTrack>) -> MediaAudioTrack? = { null },
    ): MediaInfo? {
        var disc: Disc? = null
        return try {
            disc = if (path.discType == null) null else runInterruptible(IO) { openDisc(path) }
            val file = disc?.let { ProbedFile(it.script, version = null) } ?: openFile(path)
            readStreams(file, if (disc == null) LogLevel.QUIET else LogLevel.ERROR).toMediaInfo(file, disc, chooseAudio)
        } catch (e: CancellationException) {
            throw e
        } catch (e: DiscException) {
            throw e
        } catch (e: Exception) {
            // ffprobe also fails when the player was closed.
            currentCoroutineContext().ensureActive()
            if (disc != null && e is JaffreeException) throw e.toDiscException()
            logger.error("Failed to analyze media file: ${path.fileName}", e)
            null
        }
    }

    /** The version is read first, as the file can be replaced while it is analyzed. */
    private suspend fun openFile(path: Path): ProbedFile {
        val version = withContext(IO) {
            try {
                if (path.discType == null) path.fileVersion() else null
            } catch (_: IOException) {
                null
            }
        }
        return ProbedFile(path, version)
    }

    private suspend fun readStreams(
        file: ProbedFile,
        logLevel: LogLevel,
    ): FFprobeResult =
        streamCache.find(file.takeIf { it.version != null }) {
            runInterruptible(IO) {
                ffprobe()
                    .setLogLevel(logLevel)
                    .setMediaInput(file.path)
                    .setShowFormat(true)
                    .setShowStreams(true)
                    .setShowChapters(true)
                    .execute()
            }
        }

    /** What is needed to draw [track] into the video, only for image subtitles inside of the file. */
    suspend fun findImageSubtitle(
        path: Path,
        info: MediaInfo,
        track: SubtitleTrack,
    ): ImageSubtitle {
        val streamIndex = checkNotNull(track.streamIndex())
        val file = if (info.discScript == null) openFile(path) else ProbedFile(info.discScript, version = null)
        // Every change during playback needs it again.
        return canvasCache.find((file to streamIndex).takeIf { file.version != null }) {
            findImageSubtitle(ffprobe, file.path, info, streamIndex, track.codec)
        }
    }

    /**
     * Find a keyframe near every [interval] without reading the whole file.
     * Returns null when the file can't be cut reliably on its keyframes.
     *
     * @param mustFind false when it may also return null because it isn't known yet.
     */
    suspend fun findKeyframes(
        path: Path,
        info: MediaInfo,
        interval: Duration,
        mustFind: Boolean = true,
    ): List<Duration>? {
        val video = info.video ?: return null
        if (!info.hasIndex) return null
        val positions = generateSequence(ZERO) { it + interval }
            .takeWhile { it < info.runtime }
            .map { (it + info.start).inWholeSeconds }
            .toList()
        return try {
            val file = openFile(path)
            val times = findIndexedKeyframes(file, info, video, positions)
                ?: seekKeyframes(file, video, positions, if (mustFind) Duration.INFINITE else searchTimeout)
                ?: return null
            val keyframes = times.map { it.seconds - info.start }
            // Trimmed files can start between keyframes, and seeking them is unreliable.
            val startsWithKeyframe = keyframes.isNotEmpty() &&
                (keyframes.first() - video.start).absoluteValue <= TIME_TOLERANCE
            if (startsWithKeyframe && isSeekable(file, info, keyframes.last())) {
                keyframes.map { it.coerceAtLeast(ZERO) }
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.error("Failed to find keyframes: ${path.fileName}", e)
            null
        }
    }

    /** Reads at each of the [positions], which are thousands in a long film. */
    private suspend fun seekKeyframes(
        file: ProbedFile,
        video: MediaInfo.VideoTrack,
        positions: List<Long>,
        timeout: Duration,
    ): List<Double>? =
        search(PacketQuery(file, video.index, positions.joinToString(",") { "$it%+#1" }), timeout)
            ?.filter { it.isKeyframe }
            ?.mapNotNull { it.time?.toDouble() }
            ?.distinct()
            ?.sorted()

    /** The same as [seekKeyframes] from the index of the file, null when it has none that fits to the video. */
    private suspend fun findIndexedKeyframes(
        file: ProbedFile,
        info: MediaInfo,
        video: MediaInfo.VideoTrack,
        positions: List<Long>,
    ): List<Double>? {
        val index = runInterruptible(IO) {
            try {
                readKeyframeIndex(file.path, info.formats, video.index)
            } catch (e: IOException) {
                logger.debug("Failed to read the index of {}", file.path.fileName, e)
                null
            }
        } ?: return null
        val keyframes = positions
            .map { position -> index[index.binarySearch(position.toDouble()).let { if (it < 0) -it - 2 else it }.coerceAtLeast(0)] }
            .distinct()
        val checked = (0..<CHECKED_KEYFRAMES).map { keyframes[it * keyframes.lastIndex / (CHECKED_KEYFRAMES - 1)] }.distinct()
        val found = readPackets(file, video.index, checked.joinToString(",") { "%.3f%%+#1".format(Locale.ROOT, it + 0.01) })
        if (found.size != checked.size || !found.all { it.isKeyframe }) return null
        val differences = found.zip(checked) { packet, time -> (packet.time ?: return null) - time }
        // ffmpeg moves all times of some files by a frame.
        val shift = differences.first()
        val isCorrect = abs(shift) <= TIME_TOLERANCE.toDouble(SECONDS) && differences.all { abs(it - shift) <= INDEX_TOLERANCE }
        if (!isCorrect) return null
        return if (abs(shift) <= INDEX_TOLERANCE) keyframes else keyframes.map { it + shift }
    }

    /** Some fragmented mp4 files are seeked to an earlier keyframe than requested. */
    private suspend fun isSeekable(
        file: ProbedFile,
        info: MediaInfo,
        keyframe: Duration,
    ): Boolean {
        if ("mp4" !in info.formats) return true
        val target = (info.start + keyframe + 10.milliseconds).toDouble(SECONDS)
        val found = readPackets(file, info.video!!.index, "%.3f%%+#1".format(Locale.ROOT, target)).firstOrNull()?.time
        return found != null && (found.toDouble().seconds - info.start - keyframe).absoluteValue <= TIME_TOLERANCE
    }

    /**
     * Whether [converted] has everything of the [original] in [path]. ffmpeg takes a place that can't be read for the end of the
     * file, and doesn't fail. A file that was cut off before has nothing more to convert.
     */
    internal suspend fun isWhole(
        converted: MediaInfo,
        path: Path,
        original: MediaInfo,
    ): Boolean {
        if (converted.runtime < original.runtime * MIN_CONVERTED_SHARE) return false
        if (converted.runtime + END_TOLERANCE >= original.runtime) return true
        val lastKeyframe = findLastKeyframe(path, original) ?: return true
        return lastKeyframe <= converted.runtime + END_TOLERANCE
    }

    /** When the last keyframe that can be read is shown, null when that isn't known. Doesn't read the whole file. */
    private suspend fun findLastKeyframe(
        path: Path,
        info: MediaInfo,
    ): Duration? {
        // The times of other containers can jump, and ffmpeg closes such gaps.
        val video = info.video?.takeIf { info.hasIndex } ?: return null
        return try {
            val end = (info.start + info.runtime).toDouble(SECONDS)
            val packet = readPackets(openFile(path), video.index, "%.3f%%+#1".format(Locale.ROOT, end)).firstOrNull()
            packet?.takeIf { it.isKeyframe }?.time?.let { it.toDouble().seconds - info.start }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to find the end of {}", path.fileName, e)
            null
        }
    }

    private suspend fun readPackets(
        file: ProbedFile,
        streamIndex: Int,
        intervals: String,
    ): List<PacketTime> = readPackets(PacketQuery(file, streamIndex, intervals))

    private suspend fun readPackets(query: PacketQuery): List<PacketTime> =
        packetCache.find(query.takeIf { it.file.version != null }) {
            val result = runInterruptible(IO) {
                ffprobe()
                    .setLogLevel(LogLevel.QUIET)
                    .setMediaInput(query.file.path)
                    .apply { if (!query.readsAll) setSelectStreams(query.streamIndex.toString()) }
                    .setReadIntervals(query.intervals)
                    .setShowEntries("packet=pts_time,flags,stream_index")
                    .execute()
            }
            result.packets
                .filter { it.streamIndex == query.streamIndex }
                .map { PacketTime(it.ptsTime, isKeyframe = it.flags.orEmpty().startsWith("K")) }
        }

    /**
     * For what can take minutes in files without a usable index. It goes on after the [timeout] and is remembered.
     * Everybody who needs it meanwhile shares the time.
     *
     * @return null when it isn't known yet.
     */
    private suspend fun search(
        query: PacketQuery,
        timeout: Duration,
    ): List<PacketTime>? {
        val search = searches.computeIfAbsent(query) {
            val packets = scope.async {
                try {
                    readPackets(query)
                } finally {
                    searches.remove(query)
                }
            }
            PacketSearch(packets)
        }
        return withTimeoutOrNull(timeout - search.startedAt.elapsedNow()) { search.packets.await() }.also {
            if (it == null) logger.warn("Playing {} without waiting any longer for its analysis", query.file.path.fileName)
        }
    }

    private suspend fun FFprobeResult.toMediaInfo(
        file: ProbedFile,
        disc: Disc?,
        chooseAudio: (List<MediaAudioTrack>) -> MediaAudioTrack?,
    ): MediaInfo? {
        val fileStart = format.startTime?.toDouble() ?: 0.0
        val formats = format.formatName
            .orEmpty()
            .split(",")
            .toSet()
        val isMatroska = "matroska" in formats
        val fileDuration = format.duration?.toDouble() ?: return null
        // Matroska reports the end of the file instead of its length.
        val runtime = if (isMatroska && fileStart in 0.0..<fileDuration) fileDuration - fileStart else fileDuration
        val videoStreams = streams.filter { it.codecType == StreamType.VIDEO && it.disposition?.attachedPic != true }
        val video = videoStreams.filterNot { it.codecName in PICTURE_CODECS }.preferDefault()
            ?: videoStreams.preferDefault()
        val audioStreams = streams.filter { it.codecType == StreamType.AUDIO }
        val playableAudio = audioStreams.withIndex().filter { it.value.codecName != null }
        val audioTracks = playableAudio.map { (position, stream) ->
            val track = stream.toAudioTrack(position, stream.audioCodec)
            disc?.findLanguage(stream.index)?.let { track.copy(language = it) } ?: track
        }
        val subtitleTracks = findEmbeddedSubtitles(streams).map { track ->
            track.streamIndex()?.let { disc?.findLanguage(it) }?.let { track.copy(language = it) } ?: track
        }
        val audio = chooseAudio(audioTracks)?.let { audioStreams[it.index] }
            ?: playableAudio.map { it.value }.preferDefault()
        if (video == null && audio == null) return null
        val audioRange = audio
            ?.takeIf { video?.codecName in FMP4_CODECS && it.codecName in setOf("ac3", "eac3") }
            ?.let { findRange(file, it.index, fileStart + runtime) }
        val bitrate = if (disc == null) format.bitRate?.takeIf { it > 0 } else disc.bitrate
        val mediaStreams = listOfNotNull(video) + audioStreams
        val usesTags = areTagsPlausible(mediaStreams, bitrate)
        return MediaInfo(
            formats = formats,
            runtime = runtime.seconds,
            video = video?.run {
                val reportedStart = startTime?.toDouble() ?: fileStart
                // Streams that start far into the file are reported to start at zero.
                val firstFrame = readPackets(file, index, "%+#1")
                    .firstOrNull()
                    ?.time
                    ?.toDouble()
                    ?.takeIf { it - reportedStart > 1 }
                val start = ((firstFrame ?: reportedStart) - fileStart).coerceAtLeast(0.0)
                MediaInfo.VideoTrack(
                    index = index,
                    codec = codecName.orEmpty(),
                    width = width,
                    height = height,
                    hasBFrames = (hasBFrames() ?: 0) > 0,
                    start = start.seconds,
                    duration = (findMatroskaEnd(file, this, fileDuration)?.minus(fileStart + start) ?: duration?.toDouble())
                        ?.seconds,
                    profile = knownProfile,
                    level = level?.takeIf { it >= 0 },
                    bitDepth = pixFmt?.let { format ->
                        BIT_DEPTH_SUFFIX
                            .find(format)
                            ?.groupValues
                            ?.get(1)
                            ?.toInt() ?: 8
                    },
                    frameRate = avgFrameRate?.toDouble()?.takeIf { it.isFinite() && it > 0 },
                    codecTag = codecTagString,
                    dynamicRange = dynamicRange,
                    isInterlaced = fieldOrder in INTERLACED_FIELD_ORDERS,
                    rotation = sideDataList.orEmpty().firstNotNullOfOrNull { it.rotation } ?: 0,
                    pixelAspect = sampleAspectRatio?.toDouble()?.takeIf { it.isFinite() && it > 0 } ?: 1.0,
                    bitrate = findBitrate(usesTags)
                        ?: bitrate?.minus(audioStreams.sumOf { it.findBitrate(usesTags) ?: 0 })?.takeIf { it > 0 },
                    pixelFormat = pixFmt,
                )
            },
            audio = audio?.run {
                MediaInfo.AudioTrack(
                    index = index,
                    codec = audioCodec,
                    position = audioStreams.indexOf(this),
                    channels = channels,
                    profile = knownProfile,
                    start = audioRange?.let { (first, _) -> (first - fileStart).seconds },
                    end = audioRange?.let { (_, last) -> (last - fileStart).seconds },
                    bitrate = findBitrate(usesTags),
                )
            },
            start = fileStart.seconds,
            container = findContainer(formats, file.path),
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
            bitrate = bitrate,
            chapters = findChapters(fileStart, runtime),
            discScript = disc?.script,
        )
    }

    private fun FFprobeResult.findChapters(
        fileStart: Double,
        runtime: Double,
    ): List<MediaInfo.Chapter> =
        chapters
            .orEmpty()
            .mapNotNull { chapter ->
                val start = ((chapter.startTime ?: return@mapNotNull null) - fileStart).coerceAtLeast(0.0)
                val end = ((chapter.endTime ?: return@mapNotNull null) - fileStart).coerceAtMost(runtime)
                if (start >= end) return@mapNotNull null
                val title = chapter
                    .getTag("title")
                    ?.trim()
                    ?.take(MAX_TITLE_LENGTH)
                    ?.ifEmpty { null }
                MediaInfo.Chapter(start.seconds, end.seconds, title)
            }.sortedBy { it.start }

    /** The times of the first packet and of the last one, or the first twice when there is none near the end. Null when it isn't known. */
    private suspend fun findRange(
        file: ProbedFile,
        streamIndex: Int,
        fileEnd: Double,
    ): Pair<Double, Double>? {
        val first = readPackets(file, streamIndex, "%+#1").firstNotNullOfOrNull { it.time?.toDouble() } ?: return null
        val last = AUDIO_TAILS.firstNotNullOfOrNull { length ->
            val start = (fileEnd - length.toDouble(SECONDS)).coerceAtLeast(0.0)
            // ffprobe would read the whole file to find the start of the sound alone.
            val packets = search(PacketQuery(file, streamIndex, "%.3f%%".format(Locale.ROOT, start), readsAll = true), searchTimeout)
                ?: return null
            packets
                .mapNotNull { it.time?.toDouble() }
                .maxOrNull()
        }
        return first to maxOf(first, last ?: first)
    }

    private fun FFprobeResult.findContainer(
        formats: Set<String>,
        path: Path,
    ): String? =
        when {
            // Files without a brand are older than mp4.
            "mov" in formats -> if ((format.getTag("major_brand") ?: "qt").trim() == "qt") "mov" else "mp4"

            "matroska" in formats -> if (path.extension.equals("webm", ignoreCase = true)) "webm" else "mkv"

            "avi" in formats -> "avi"

            "mpegts" in formats -> "ts"

            // All others that players of music know are named like their files.
            else -> AUDIO_CONTAINERS.firstOrNull(formats::contains)
        }

    private val Stream.audioCodec: String
        get() = when {
            codecName.startsWith("pcm_") -> "pcm"

            // Some decoders of eac3 reject Atmos.
            codecName == "eac3" && "Atmos" in knownProfile.orEmpty() -> "eac3_joc"

            else -> codecName
        }

    /** Tools that don't know the bitrate tags keep them when they encode a file, then they don't add up to its [total]. */
    private fun areTagsPlausible(
        streams: List<Stream>,
        total: Long?,
    ): Boolean {
        if (total == null) return true
        val bitrates = streams.map { it.taggedBitrate }
        val sum = bitrates.sumOf { it ?: 0 }
        return sum <= total * 1.05 && (null in bitrates || sum >= total * 0.85)
    }

    private val Stream.taggedBitrate: Long?
        get() = BITRATE_TAGS.firstNotNullOfOrNull { tag -> getTag(tag)?.toLongOrNull()?.takeIf { it > 0 } }

    /** Raw video exceeds the range of [Stream.getBitRate]. */
    private fun Stream.findBitrate(usesTags: Boolean): Long? =
        probeData.getLong("bit_rate")?.takeIf { it > 0 } ?: taggedBitrate.takeIf { usesTags }

    private val Stream.knownProfile: String?
        get() = profile.takeUnless { it == "unknown" }

    private val Stream.dynamicRange: DynamicRange
        get() {
            val compatibility = sideDataList.orEmpty().firstNotNullOfOrNull { it.getLong("dv_bl_signal_compatibility_id") }
            return when {
                compatibility == 0L -> DynamicRange.DOLBY_VISION
                colorTransfer == "smpte2084" -> DynamicRange.HDR10
                colorTransfer == "arib-std-b67" -> DynamicRange.HLG
                else -> DynamicRange.SDR
            }
        }

    /** Matroska only stores when a track ends as a tag, formatted like 01:23:45.678000000. */
    private suspend fun findMatroskaEnd(
        file: ProbedFile,
        stream: Stream,
        fileDuration: Double,
    ): Double? {
        val parts = stream.getTag("DURATION")?.split(":")?.map { it.toDoubleOrNull() ?: return null } ?: return null
        val end = parts.fold(0.0) { total, part -> total * 60 + part }
        if (end > fileDuration / 2) return end
        // Tools that don't know the tag leave the value of another file behind.
        val lastKeyframe = readPackets(file, stream.index, "${fileDuration.toInt()}%+#1").firstOrNull()?.time ?: return end
        return end.takeIf { lastKeyframe.toDouble() <= it }
    }

    private fun List<Stream>.preferDefault(): Stream? = firstOrNull { it.disposition?.default == true } ?: firstOrNull()
}

private fun Disc.findLanguage(streamIndex: Int): String? = languageOf(streamIndex)?.let(::normalizeLanguage)

/** @param input a file, or the script of a disc. */
internal fun FFprobe.setMediaInput(input: Path): FFprobe {
    discInputArguments(input).forEach { addArgument(it) }
    return setInput(input)
}
