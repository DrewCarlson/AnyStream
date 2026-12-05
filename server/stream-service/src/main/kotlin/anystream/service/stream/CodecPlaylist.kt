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

import anystream.service.stream.encoding.VideoTarget

/** The names of copied audio in playlists, everything else is AAC. */
private val AUDIO_CODECS = mapOf("ac3" to "ac-3", "eac3" to "ec-3", "eac3_joc" to "ec-3")
private val AAC_PROFILES = mapOf("HE-AAC" to "mp4a.40.5", "HE-AACv2" to "mp4a.40.29")
private const val AAC = "mp4a.40.2"

/**
 * A playlist that only refers to the one with the segments of [plan], and tells which codecs they have. Browsers don't
 * find out by themselves, except for H.264.
 *
 * @return null for everything that players get without it, as they do with the original tracks. This includes HDR,
 * because players can refuse a playlist that has nothing else when the screen doesn't support it.
 */
internal fun createCodecPlaylist(
    token: String,
    plan: StreamPlan,
): String? {
    if (!plan.usesEfficientCodec || plan.videoTarget == VideoTarget.HEVC_HDR10) return null
    return buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-STREAM-INF:${plan.describeEfficientCodec()},CLOSED-CAPTIONS=NONE")
        appendLine("playlist.m3u8?token=$token&size=0")
    }
}

/** What a playlist tells about video for which [StreamPlan.usesEfficientCodec] is true. */
internal fun StreamPlan.describeEfficientCodec(): String {
    val size = checkNotNull(frameSize)
    // The level covers the most when the frame rate isn't known.
    val mostFrames = frameRate ?: encodeLimit?.frameRate?.toDouble()
    val codecs = listOfNotNull(videoTarget.codecString(size, mostFrames), audioCodecString)
    return "BANDWIDTH=$bandwidth,RESOLUTION=${size.width}x${size.height},CODECS=\"${codecs.joinToString(",")}\""
}

private val StreamPlan.audioCodecString: String?
    get() {
        val audio = info.audio ?: return null
        return if (copyAudio) AUDIO_CODECS[audio.codec] ?: AAC_PROFILES[audio.profile] ?: AAC else AAC
    }
