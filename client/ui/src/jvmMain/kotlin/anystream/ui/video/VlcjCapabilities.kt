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

// Decoded by the plugins of the bundled libvlc 3.0.23, Linux uses the installed VLC.
private val VIDEO_CODECS = listOf(
    "h264",
    "hevc",
    "av1",
    "vp8",
    "vp9",
    "mpeg4",
    "mpeg2video",
    "vc1",
    "prores",
)

private val HLS_AUDIO_CODECS = listOf("aac", "ac3", "eac3", "eac3_joc")

private val AUDIO_CODECS = HLS_AUDIO_CODECS +
    listOf("mp3", "mp2", "dts", "opus", "vorbis", "flac", "alac", "pcm")

private val H264_HLS_PROFILES = setOf("Constrained Baseline", "Baseline", "Main", "High")

// HDR is shown without tone mapping. Dolby Vision without a base layer would get wrong colors.
private val DYNAMIC_RANGES = setOf(DynamicRange.SDR, DynamicRange.HDR10, DynamicRange.HLG)

/**
 * What VLC plays, it can't be asked. There are no size limits because a slow
 * software decoder is still better than encoding the same size on the server.
 */
internal fun vlcjCapabilities(): ClientCapabilities {
    val video = VIDEO_CODECS.map(::videoFormat)
    val audio = AUDIO_CODECS.map(::AudioFormat)
    val hlsAudio = HLS_AUDIO_CODECS.map(::AudioFormat)
    return ClientCapabilities(
        // Without ts, VLC can't seek it by time over http.
        direct = listOf(
            PlayableFormat(setOf("mkv", "webm", "avi"), video, audio + AudioFormat("truehd")),
            // VLC finds no TrueHD track in mp4 files and would play them without sound.
            PlayableFormat(setOf("mp4", "mov"), video, audio),
            PlayableFormat(setOf("mp3", "flac", "ogg", "wav", "aiff"), audio = audio),
        ),
        hls = listOf(
            PlayableFormat(
                containers = setOf("ts"),
                video = listOf(VideoFormat("h264", profiles = H264_HLS_PROFILES, maxBitDepth = 8)),
                audio = hlsAudio,
            ),
            PlayableFormat(setOf("fmp4"), listOf(videoFormat("hevc")), hlsAudio),
        ),
        selectsAudioTrack = true,
    )
}

private fun videoFormat(codec: String) = VideoFormat(codec, dynamicRanges = DYNAMIC_RANGES)
