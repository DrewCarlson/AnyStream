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
package anystream.service.stream

import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.PlaybackRequest
import anystream.models.VideoFormat

/** H.264 that all decoders support, as older clients only report codec names. */
internal val H264_PROFILES = setOf("Baseline", "Constrained Baseline", "Main", "High")

/** The capabilities of the client, older ones only play HLS. */
internal fun PlaybackRequest.toCapabilities(): ClientCapabilities {
    capabilities?.let { return it }
    val format = PlayableFormat(
        containers = setOf("ts", "fmp4"),
        video = supportedVideoCodecs.map(::normalizeCodecName).map { codec ->
            VideoFormat(
                codec = codec,
                profiles = H264_PROFILES.takeIf { codec == "h264" },
                maxBitDepth = 8.takeIf { codec == "h264" },
                dynamicRanges = DynamicRange.entries.toSet(),
            )
        },
        audio = supportedAudioCodecs
            .map(::normalizeCodecName)
            .flatMap { if (it == "eac3") listOf(it, "eac3_joc") else listOf(it) }
            .map { AudioFormat(it) },
    )
    return ClientCapabilities(hls = listOf(format))
}

/** Map client codec names to the names used by ffmpeg. */
private fun normalizeCodecName(name: String): String {
    val codec = name.lowercase()
    return when {
        codec.startsWith("h265") || codec.startsWith("hevc") -> "hevc"
        codec.startsWith("avc") || codec.startsWith("h264") -> "h264"
        codec == "ac-3" -> "ac3"
        codec == "ec-3" || codec == "e-ac-3" -> "eac3"
        codec.startsWith("aac") -> "aac"
        else -> codec
    }
}
