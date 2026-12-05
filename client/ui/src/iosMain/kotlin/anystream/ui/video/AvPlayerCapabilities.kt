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
package anystream.ui.video

import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.VideoFormat
import anystream.models.VideoLimit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionPortDescription
import platform.AVFAudio.currentRoute
import platform.AVFAudio.maximumOutputNumberOfChannels
import platform.AVFoundation.AVURLAsset
import platform.CoreMedia.kCMVideoCodecType_AV1
import platform.CoreMedia.kCMVideoCodecType_DolbyVisionHEVC
import platform.VideoToolbox.VTIsHardwareDecodeSupported

private val VIDEO_LIMITS = listOf(VideoLimit(4096, 2160, 60))

private val H264_PROFILES = setOf("Constrained Baseline", "Baseline", "Main", "High")

private val SDR_AND_HDR = setOf(DynamicRange.SDR, DynamicRange.HDR10, DynamicRange.HLG)

/** Highest first, higher levels are never played directly. */
private val H264_LEVELS = listOf(52, 51, 50, 42, 41, 40)
private val HEVC_LEVELS = listOf(180, 156, 153, 150, 123, 120)
private val AV1_LEVELS = listOf(16, 13, 12, 9, 8)

private val HLS_AUDIO_CODECS = setOf("aac", "ac3", "eac3", "eac3_joc")

/** What AVPlayer can play. HDR is included whatever the display can show. */
internal suspend fun findAvPlayerCapabilities(): ClientCapabilities =
    withContext(Dispatchers.Default) {
        createAvPlayerCapabilities(
            // Before iOS 17 all codecs are read as if they were in an mp4 file.
            isPlayable = { AVURLAsset.isPlayableExtendedMIMEType("video/mp4; codecs=\"$it\"") },
            hasAv1Decoder = VTIsHardwareDecodeSupported(kCMVideoCodecType_AV1),
            hasDolbyVisionDecoder = VTIsHardwareDecodeSupported(kCMVideoCodecType_DolbyVisionHEVC),
        ).copy(outputChannels = findOutputChannels())
    }

/** Headphones with spatial audio have two channels, but make surround sound audible. */
private fun findOutputChannels(): Int {
    val session = AVAudioSession.sharedInstance()
    val isSpatial = session.currentRoute.outputs.any { (it as AVAudioSessionPortDescription).spatialAudioEnabled }
    return if (isSpatial) 6 else session.maximumOutputNumberOfChannels.toInt()
}

/**
 * AVPlayer also accepts formats that it plays without picture or sound,
 * so [isPlayable] can only remove formats from those that are known to work.
 */
internal fun createAvPlayerCapabilities(
    isPlayable: (codecs: String) -> Boolean,
    hasAv1Decoder: Boolean,
    hasDolbyVisionDecoder: Boolean,
): ClientCapabilities {
    val h264 = H264_LEVELS.firstOrNull { isPlayable("avc1.6400${it.toString(16)}") }?.let { level ->
        VideoFormat(
            codec = "h264",
            profiles = H264_PROFILES,
            maxLevel = level,
            maxBitDepth = 8,
            limits = VIDEO_LIMITS,
            codecTags = setOf("avc1"),
            interlaced = false,
        )
    }
    val hevcMain = HEVC_LEVELS.firstOrNull { isPlayable("hvc1.1.6.L$it.B0") }?.let { level ->
        createHevcFormat("Main", level, bitDepth = 8)
    }
    val hevcMain10 = HEVC_LEVELS.firstOrNull { isPlayable("hvc1.2.4.L$it.B0") }?.let { level ->
        createHevcFormat("Main 10", level, bitDepth = 10)
    }
    val dolbyVision = createHevcFormat("Main 10", HEVC_LEVELS.first(), bitDepth = 10)
        .copy(dynamicRanges = setOf(DynamicRange.DOLBY_VISION), codecTags = setOf("dvh1"))
        .takeIf { hasDolbyVisionDecoder && isPlayable("dvh1.05.06") }
    val av1 = AV1_LEVELS
        .takeIf { hasAv1Decoder }
        ?.firstOrNull { isPlayable("av01.0.${it.toString().padStart(2, '0')}M.10") }
        ?.let { level ->
            VideoFormat(
                codec = "av1",
                profiles = setOf("Main"),
                maxLevel = level,
                maxBitDepth = 10,
                limits = VIDEO_LIMITS,
                dynamicRanges = SDR_AND_HDR,
                codecTags = setOf("av01"),
                interlaced = false,
            )
        }

    val hevc = listOfNotNull(hevcMain, hevcMain10)
    val movVideo = listOfNotNull(h264) + hevc + listOfNotNull(dolbyVision)
    val audio = buildList {
        add(AudioFormat("aac", 8))
        if (isPlayable("alac")) add(AudioFormat("alac", 8))
        if (isPlayable("ac-3")) add(AudioFormat("ac3", 6))
        if (isPlayable("ec-3")) {
            add(AudioFormat("eac3", 8))
            add(AudioFormat("eac3_joc", 8))
        }
    }
    val flac = AudioFormat("flac", 8).takeIf { isPlayable("fLaC") }
    val hlsAudio = audio.filter { it.codec in HLS_AUDIO_CODECS }
    return ClientCapabilities(
        direct = listOf(
            PlayableFormat(setOf("mp4"), movVideo + listOfNotNull(av1), audio + listOfNotNull(flac)),
            // The sound of mp3 is missing in mp4 files.
            PlayableFormat(setOf("mov"), movVideo, audio + AudioFormat("mp3", 2) + AudioFormat("pcm", 8)),
            PlayableFormat(
                containers = setOf("mp3", "flac", "wav", "aiff"),
                audio = listOfNotNull(AudioFormat("mp3", 2), AudioFormat("pcm", 8), flac),
            ),
        ),
        // Segments get the right codec tag, whatever the file has.
        hls = listOf(
            PlayableFormat(setOf("ts"), listOfNotNull(h264?.copy(codecTags = null)), hlsAudio),
            PlayableFormat(setOf("fmp4"), (hevc + listOfNotNull(av1)).map { it.copy(codecTags = null) }, hlsAudio),
        ),
    )
}

private fun createHevcFormat(
    profile: String,
    level: Int,
    bitDepth: Int,
) = VideoFormat(
    codec = "hevc",
    profiles = setOf(profile),
    maxLevel = level,
    maxBitDepth = bitDepth,
    limits = VIDEO_LIMITS,
    dynamicRanges = SDR_AND_HDR,
    // Tracks with other tags are played without a picture.
    codecTags = setOf("hvc1"),
    interlaced = false,
)
