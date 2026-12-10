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

import anystream.models.SubtitleTrack
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.encodedSize
import anystream.service.stream.encoding.overlaySize

/** The levels of H.264 with the most blocks of 16x16 pixels in a picture and in a second. Hardware doesn't use lower ones. */
private val LEVELS = listOf(
    Triple(31, 3_600, 108_000),
    Triple(32, 5_120, 216_000),
    Triple(40, 8_192, 245_760),
    Triple(42, 8_704, 522_240),
    Triple(51, 36_864, 983_040),
    Triple(52, 36_864, 2_073_600),
)

/** The names in playlists, for audio that is copied. Others would need more details. */
private val COPIED_AUDIO_CODECS = mapOf("ac3" to "ac-3", "eac3" to "ec-3")

/**
 * Lists a video in several [sizes], which have to be encoded. The player starts with the first entry or its own choice,
 * so [start] comes first. Entries are referred to by their position in [sizes].
 *
 * @param subtitles only text, listed for all sizes.
 */
internal fun createMasterPlaylist(
    token: String,
    sizes: List<StreamPlan>,
    start: StreamPlan,
    subtitles: List<SubtitleTrack> = emptyList(),
): String =
    buildString {
        appendLine("#EXTM3U")
        appendSubtitles(token, subtitles)
        val group = if (subtitles.isEmpty()) "" else ",SUBTITLES=\"$SUBTITLE_GROUP\""
        (listOf(start) + (sizes - start)).forEach { plan ->
            appendLine("#EXT-X-STREAM-INF:${plan.describe()}$group")
            appendLine("playlist.m3u8?token=$token&size=${sizes.indexOf(plan)}")
        }
    }

private fun StreamPlan.describe(): String {
    val size = checkNotNull(frameSize)
    return listOfNotNull(
        "BANDWIDTH=$bandwidth",
        "RESOLUTION=${size.width}x${size.height}",
        codecs?.let { "CODECS=\"$it\"" },
        "CLOSED-CAPTIONS=NONE",
    ).joinToString(",")
}

/** Of the encoded video. */
internal val StreamPlan.frameSize: FrameSize?
    get() = info.video?.let { video -> subtitle?.let { video.overlaySize(it, encodeLimit) } ?: video.encodedSize(encodeLimit) }

/** The name of encoded H.264 as in RFC 6381, null when its level isn't known. */
internal val StreamPlan.h264Codec: String?
    get() {
        val size = frameSize ?: return null
        val blocks = (size.width + 15) / 16 * ((size.height + 15) / 16)
        // Fields of interlaced video become pictures.
        val sourceRate = info.video?.run { frameRate?.times(if (isInterlaced) 2 else 1) } ?: return null
        val frameRate = minOf(sourceRate, encodeLimit?.frameRate?.toDouble() ?: sourceRate)
        val (level) = LEVELS.find { (_, most, rate) -> blocks <= most && blocks * frameRate <= rate } ?: return null
        return "avc1.4d40${level.toString(16)}"
    }

/** Null when it isn't known exactly, players find out by themselves then. */
private val StreamPlan.codecs: String?
    get() {
        val video = h264Codec ?: return null
        val audio = info.audio ?: return video
        val audioCodec = when {
            !copyAudio || (audio.codec == "aac" && audio.profile == "LC") -> "mp4a.40.2"
            else -> COPIED_AUDIO_CODECS[audio.codec] ?: return null
        }
        return "$video,$audioCodec"
    }
