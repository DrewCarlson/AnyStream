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
package anystream.util

import anystream.libs.VideoJs
import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.await
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import web.dom.document
import web.html.CanPlayTypeResult
import web.html.HtmlTagName
import web.html.maybe
import web.html.probably
import web.mediacapabilities.AudioConfiguration
import web.mediacapabilities.MediaCapabilitiesDecodingInfo
import web.mediacapabilities.MediaDecodingConfiguration
import web.mediacapabilities.MediaDecodingType
import web.mediacapabilities.VideoConfiguration
import web.mediacapabilities.file
import web.mediacapabilities.mediaSource
import web.mediasource.MediaSource
import web.navigator.navigator
import kotlin.js.Promise
import kotlin.time.Duration.Companion.seconds

private val FULL_HD = VideoLimit(1920, 1080, 30)

// The largest ones first, they usually include all the others.
private val LIMITS = listOf(
    VideoLimit(3840, 2160, 60),
    VideoLimit(3840, 2160, 30),
    VideoLimit(2560, 1440, 60),
    VideoLimit(2560, 1440, 30),
    VideoLimit(1920, 1080, 60),
    FULL_HD,
)

/** A kind of video to ask the browser for. */
private class VideoProbe(
    val codec: String,
    val profiles: Set<String>?,
    val bitDepth: Int,
    val containers: Set<String>,
    /** The level that each of the [LIMITS] needs. */
    val levels: List<Int>,
    /** The highest first, empty if ffprobe doesn't report the level of this codec. */
    val maxLevels: List<Int> = emptyList(),
    val dynamicRanges: Set<DynamicRange> = if (bitDepth > 8) HDR_RANGES else setOf(DynamicRange.SDR),
    /** How mp4 files can label the codec, if that matters to some browsers. */
    val codecTags: List<String> = emptyList(),
    val codecString: (level: Int) -> String,
)

private class AudioProbe(
    val codecs: List<String>,
    val containers: Set<String>,
    val contentType: String,
)

// How HDR looks on the display is up to the browser, it only has to decode the bit depth.
private val HDR_RANGES = setOf(DynamicRange.SDR, DynamicRange.HDR10, DynamicRange.HLG)

private val H264 = VideoProbe(
    codec = "h264",
    profiles = setOf("Constrained Baseline", "Baseline", "Main", "High"),
    bitDepth = 8,
    containers = setOf("mp4", "mkv"),
    levels = listOf(52, 51, 51, 50, 42, 40),
    maxLevels = listOf(62, 52, 51, 50, 42, 41, 40),
    codecTags = listOf("avc1", "avc3"),
    codecString = { level -> "avc1.6400${level.toString(16)}" },
)

private val HEVC_MAIN = VideoProbe(
    codec = "hevc",
    profiles = setOf("Main"),
    bitDepth = 8,
    containers = setOf("mp4", "mkv"),
    levels = listOf(153, 150, 150, 150, 123, 120),
    maxLevels = listOf(186, 183, 156, 153, 150, 123, 120),
    codecTags = listOf("hvc1", "hev1"),
    codecString = { level -> "hvc1.1.6.L$level.B0" },
)

private val HEVC_MAIN_10 = VideoProbe(
    codec = "hevc",
    profiles = setOf("Main 10"),
    bitDepth = 10,
    containers = HEVC_MAIN.containers,
    levels = HEVC_MAIN.levels,
    maxLevels = HEVC_MAIN.maxLevels,
    codecTags = HEVC_MAIN.codecTags,
    codecString = { level -> "hvc1.2.4.L$level.B0" },
)

private val VIDEO_PROBES = listOf(
    H264,
    VideoProbe(
        codec = "h264",
        profiles = setOf("High 10"),
        bitDepth = 10,
        containers = H264.containers,
        levels = H264.levels,
        maxLevels = H264.maxLevels,
        codecTags = H264.codecTags,
        codecString = { level -> "avc1.6e00${level.toString(16)}" },
    ),
    HEVC_MAIN,
    HEVC_MAIN_10,
    // Profile 5, its levels differ from the ones of HEVC.
    VideoProbe(
        codec = "hevc",
        profiles = setOf("Main 10"),
        bitDepth = 10,
        containers = setOf("mp4"),
        levels = listOf(9, 7, 9, 7, 5, 4),
        dynamicRanges = setOf(DynamicRange.DOLBY_VISION),
        codecTags = listOf("dvh1"),
        codecString = { level -> "dvh1.05.${level.twoDigits()}" },
    ),
    av1Probe(bitDepth = 8),
    av1Probe(bitDepth = 10),
    vp9Probe(profile = 0, bitDepth = 8),
    vp9Probe(profile = 2, bitDepth = 10),
    VideoProbe(
        codec = "vp8",
        profiles = null,
        bitDepth = 8,
        containers = setOf("webm", "mkv"),
        levels = LIMITS.map { 0 },
        codecString = { "vp8" },
    ),
)

// MP3 is missing because Firefox and Safari fail to play it next to video in mp4 or mkv.
private val AUDIO_PROBES = listOf(
    AudioProbe(listOf("aac"), setOf("mp4", "mkv"), "audio/mp4; codecs=\"mp4a.40.2\""),
    AudioProbe(listOf("ac3"), setOf("mp4", "mkv"), "audio/mp4; codecs=\"ac-3\""),
    AudioProbe(listOf("eac3", "eac3_joc"), setOf("mp4", "mkv"), "audio/mp4; codecs=\"ec-3\""),
    AudioProbe(listOf("flac"), setOf("mp4", "mkv"), "audio/mp4; codecs=\"fLaC\""),
    AudioProbe(listOf("alac"), setOf("mp4"), "audio/mp4; codecs=\"alac\""),
    AudioProbe(listOf("opus"), setOf("mp4"), "audio/mp4; codecs=\"opus\""),
    AudioProbe(listOf("opus"), setOf("webm", "mkv"), "audio/webm; codecs=\"opus\""),
    AudioProbe(listOf("vorbis"), setOf("webm", "mkv"), "audio/webm; codecs=\"vorbis\""),
)

/** Files with only sound. */
private val AUDIO_FILES = listOf(
    AudioProbe(listOf("mp3"), setOf("mp3"), "audio/mpeg"),
    AudioProbe(listOf("flac"), setOf("flac"), "audio/flac"),
    AudioProbe(listOf("vorbis"), setOf("ogg"), "audio/ogg; codecs=\"vorbis\""),
    AudioProbe(listOf("opus"), setOf("ogg"), "audio/ogg; codecs=\"opus\""),
    AudioProbe(listOf("pcm"), setOf("wav"), "audio/wav"),
)

private val HLS_AUDIO_CODECS = setOf("aac", "ac3", "eac3", "eac3_joc")
private val DASH_AUDIO_CODECS = HLS_AUDIO_CODECS + "opus"

/** Playlists don't tell video.js what it needs to know about copies of most of these, a DASH manifest does. */
private val DASH_VIDEO_PROBES = listOf(
    H264,
    HEVC_MAIN,
    HEVC_MAIN_10,
    av1Probe(bitDepth = 8),
    av1Probe(bitDepth = 10),
    vp9Probe(profile = 0, bitDepth = 8),
    vp9Probe(profile = 2, bitDepth = 10),
)

private val MIME_TYPES = mapOf(
    "mp4" to "video/mp4",
    "mkv" to "video/x-matroska",
    "webm" to "video/webm",
)

private val capabilities = MainScope().async(start = CoroutineStart.LAZY) {
    try {
        detectCapabilities()
    } catch (e: Throwable) {
        println("[player] failed to detect capabilities: $e")
        ClientCapabilities(hls = hlsFormats())
    }
}

private var answersDecodingInfo = true

/** What this browser plays with video.js. Only the speakers are asked for every time, as they can change. */
suspend fun videoJsCapabilities(): ClientCapabilities = capabilities.await().copy(outputChannels = findOutputChannels())

/** Null when the browser doesn't tell. */
private fun findOutputChannels(): Int? =
    try {
        val context = js("new (window.AudioContext || window.webkitAudioContext)()")
        val channels = context.destination.maxChannelCount.unsafeCast<Int?>()
        // Browsers only allow a few at the same time.
        context.close()
        channels
    } catch (_: Throwable) {
        null
    }

private suspend fun detectCapabilities(): ClientCapabilities =
    coroutineScope {
        val direct = MIME_TYPES
            .filterValues(::canPlayContainer)
            .keys
            .map { container ->
                async {
                    PlayableFormat(
                        // Chrome denies video/quicktime but plays mov files that are labeled as mp4.
                        containers = if (container == "mp4") setOf("mp4", "mov") else setOf(container),
                        video = findVideoFormats(VIDEO_PROBES, container, MediaDecodingType.file),
                        audio = findAudioFormats(container, MediaDecodingType.file),
                    )
                }
            }
        val hls = async { detectHls() }
        val dash = async { detectDash() }
        ClientCapabilities(
            direct = direct.awaitAll().filter { it.video.isNotEmpty() } +
                AUDIO_FILES
                    .filter { canPlayContainer(it.contentType) }
                    .map { PlayableFormat(it.containers, audio = it.codecs.map(::AudioFormat)) },
            hls = hls.await(),
            dash = dash.await(),
        )
    }

private suspend fun detectHls(): List<PlayableFormat> =
    coroutineScope {
        val isNative = usesNativeHls()
        val type = if (isNative) MediaDecodingType.file else MediaDecodingType.mediaSource
        val h264 = async { findVideoFormat(H264, "mp4", type) }
        if (isNative) {
            val fmp4 = async { findVideoFormats(listOf(HEVC_MAIN, HEVC_MAIN_10, av1Probe(bitDepth = 8)), "mp4", type) }
            val audio = findAudioFormats("mp4", type).filter { it.codec in HLS_AUDIO_CODECS }
            hlsFormats(h264.await(), fmp4.await(), audio)
        } else {
            // video.js only reads AAC from ts segments, whatever the browser can play. It refuses copied
            // HEVC because its playlists don't tell the profile. AV1 is never copied, only encoded.
            hlsFormats(h264.await(), findVideoFormats(listOf(av1Probe(bitDepth = 8)), "mp4", type))
        }
    }

/** Empty where the browser plays HLS itself, as video.js isn't used for streams there. */
private suspend fun detectDash(): List<PlayableFormat> {
    if (usesNativeHls()) return emptyList()
    val type = MediaDecodingType.mediaSource
    val video = findVideoFormats(DASH_VIDEO_PROBES, "mp4", type)
    val format = PlayableFormat(
        containers = setOf("fmp4"),
        // The server writes the label of the segments itself.
        video = video.map { it.copy(codecTags = null) },
        audio = findAudioFormats("mp4", type).filter { it.codec in DASH_AUDIO_CODECS },
    )
    return listOfNotNull(format.takeIf { video.isNotEmpty() })
}

private fun hlsFormats(
    h264: VideoFormat? = null,
    fmp4Video: List<VideoFormat> = emptyList(),
    audio: List<AudioFormat> = listOf(AudioFormat("aac")),
): List<PlayableFormat> {
    val ts = PlayableFormat(
        containers = setOf("ts"),
        // The server encodes to this when nothing else fits, so it can't be left out.
        video = listOf(h264 ?: H264.toVideoFormat(listOf(FULL_HD), H264.levels.last())),
        audio = audio,
    )
    val fmp4 = PlayableFormat(
        containers = setOf("fmp4"),
        // The server writes the label of the segments itself.
        video = fmp4Video.map { it.copy(codecTags = null) },
        audio = audio,
    )
    return listOfNotNull(ts, fmp4.takeIf { fmp4Video.isNotEmpty() })
}

private suspend fun findVideoFormats(
    probes: List<VideoProbe>,
    container: String,
    type: MediaDecodingType,
): List<VideoFormat> =
    coroutineScope {
        probes
            .filter { container in it.containers }
            .map { probe -> async { findVideoFormat(probe, container, type) } }
            .awaitAll()
            .filterNotNull()
    }

private suspend fun findVideoFormat(
    probe: VideoProbe,
    container: String,
    type: MediaDecodingType,
): VideoFormat? {
    val mimeType = MIME_TYPES.getValue(container)
    val limits = mutableListOf<VideoLimit>()
    LIMITS.zip(probe.levels).forEach { (limit, level) ->
        // Encoding 4K on the server is worse than a few dropped frames.
        val needsSmooth = limit != VideoLimit(3840, 2160, 30)
        if (
            limits.none { it.includes(limit) } &&
            canDecodeVideo(mimeType, probe.codecString(level), limit, type, needsSmooth)
        ) {
            limits += limit
        }
    }
    if (limits.isEmpty()) return null

    suspend fun canDecode(codecString: String): Boolean {
        return canDecodeVideo(mimeType, codecString, FULL_HD, type, needsSmooth = false)
    }

    val maxLevel = probe.maxLevels.firstOrNull { level -> canDecode(probe.codecString(level)) }
    val probedTags = if (container == "mp4") probe.codecTags else emptyList()
    val codecTags = probedTags.filter { tag ->
        canDecode(tag + probe.codecString(probe.levels.last()).drop(tag.length))
    }
    if (probedTags.isNotEmpty() && codecTags.isEmpty()) return null
    return probe.toVideoFormat(limits, maxLevel, codecTags)
}

private fun VideoProbe.toVideoFormat(
    limits: List<VideoLimit>,
    maxLevel: Int?,
    codecTags: List<String> = emptyList(),
) = VideoFormat(
    codec = codec,
    profiles = profiles,
    maxLevel = maxLevel,
    maxBitDepth = bitDepth,
    limits = limits,
    dynamicRanges = dynamicRanges,
    codecTags = codecTags.toSet().ifEmpty { null },
    interlaced = false,
)

private fun VideoLimit.includes(other: VideoLimit): Boolean {
    return width >= other.width && height >= other.height && frameRate >= other.frameRate
}

private suspend fun findAudioFormats(
    container: String,
    type: MediaDecodingType,
): List<AudioFormat> =
    coroutineScope {
        AUDIO_PROBES
            .filter { container in it.containers }
            .map { probe -> async { probe.codecs.takeIf { canDecodeAudio(probe.contentType, type) } } }
            .awaitAll()
            .filterNotNull()
            .flatten()
            .map(::AudioFormat)
    }

private suspend fun canDecodeVideo(
    mimeType: String,
    codecString: String,
    limit: VideoLimit,
    type: MediaDecodingType,
    needsSmooth: Boolean,
): Boolean {
    val contentType = "$mimeType; codecs=\"$codecString\""
    val video = VideoConfiguration(
        contentType = contentType,
        width = limit.width,
        height = limit.height,
        framerate = limit.frameRate.toDouble(),
        // 0.1 bits per pixel, 50 Mbit/s for 4K at 60 fps
        bitrate = limit.width * limit.height * limit.frameRate * 0.1,
    )
    return canDecode(contentType, MediaDecodingConfiguration(type = type, video = video), needsSmooth)
}

private suspend fun canDecodeAudio(
    contentType: String,
    type: MediaDecodingType,
): Boolean {
    val audio = AudioConfiguration(contentType = contentType)
    // Safari never calls audio smooth.
    return canDecode(contentType, MediaDecodingConfiguration(type = type, audio = audio), needsSmooth = false)
}

private suspend fun canDecode(
    contentType: String,
    configuration: MediaDecodingConfiguration,
    needsSmooth: Boolean,
): Boolean {
    val info = if (answersDecodingInfo) decodingInfo(configuration) else null
    return when {
        info != null -> info.supported && (info.smooth || !needsSmooth)
        configuration.type == MediaDecodingType.file -> canPlayType(contentType) == CanPlayTypeResult.probably
        else -> MediaSource.isTypeSupported(contentType)
    }
}

/** Null if the browser doesn't have this api, rejects the content type or takes too long. */
private suspend fun decodingInfo(configuration: MediaDecodingConfiguration): MediaCapabilitiesDecodingInfo? {
    return try {
        // The suspending decodingInfo ignores the timeout.
        val answer = navigator.mediaCapabilities.decodingInfoAsync(configuration)
        withTimeout(2.seconds) { answer.unsafeCast<Promise<MediaCapabilitiesDecodingInfo>>().await() }
    } catch (_: TimeoutCancellationException) {
        // Waiting for every single question would take too long.
        answersDecodingInfo = false
        null
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
}

/** video.js refuses a file when the browser gives no answer for its type. */
private fun canPlayContainer(mimeType: String): Boolean {
    return canPlayType(mimeType).let { it == CanPlayTypeResult.maybe || it == CanPlayTypeResult.probably }
}

private fun canPlayType(contentType: String): CanPlayTypeResult {
    return document.createElement(HtmlTagName.video).canPlayType(contentType)
}

/** The same rule video.js has for overrideNative. */
private fun usesNativeHls(): Boolean {
    val browser = VideoJs.asDynamic().default.browser
    return browser.IS_ANY_SAFARI == true || browser.IS_IOS == true
}

private fun av1Probe(bitDepth: Int) =
    VideoProbe(
        codec = "av1",
        profiles = setOf("Main"),
        bitDepth = bitDepth,
        containers = setOf("mp4", "webm", "mkv"),
        levels = listOf(13, 12, 12, 12, 9, 8),
        maxLevels = listOf(17, 16, 14, 13, 12, 9, 8),
        codecString = { level -> "av01.0.${level.twoDigits()}M.${bitDepth.twoDigits()}" },
    )

private fun vp9Probe(
    profile: Int,
    bitDepth: Int,
) = VideoProbe(
    codec = "vp9",
    profiles = setOf("Profile $profile"),
    bitDepth = bitDepth,
    containers = setOf("mp4", "webm", "mkv"),
    levels = listOf(51, 50, 50, 50, 41, 40),
    codecString = { level -> "vp09.0$profile.$level.${bitDepth.twoDigits()}" },
)

private fun Int.twoDigits() = toString().padStart(2, '0')
