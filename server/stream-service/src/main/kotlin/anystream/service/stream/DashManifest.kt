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

import anystream.models.AudioTrack
import anystream.models.DynamicRange
import anystream.models.SubtitleTrack
import anystream.models.languageTag
import anystream.service.stream.encoding.VideoTarget
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration
import kotlin.time.DurationUnit.SECONDS

const val AUDIO_REPRESENTATION = "audio"
private const val VIDEO_REPRESENTATION = "video-"

private const val ROLES = "urn:mpeg:dash:role:2011"
private const val COLORS = "urn:mpeg:mpegB:cicp:"
private const val CHANNELS = "urn:mpeg:dash:23003:3:audio_channel_configuration:2011"

/** Players need a name before they start, and don't care when the level is lower. */
private const val H264_OF_UNKNOWN_LEVEL = "avc1.4d4034"

/** Only tells how much bandwidth is needed when the file doesn't. */
private const val UNKNOWN_BITRATE = 20_000_000L

/** Text needs next to nothing. */
private const val SUBTITLE_BITRATE = 1_000

/** The position in the sizes of a stream, null when it is no name of a video. */
internal fun findVideoSize(representation: String): Int? =
    representation.takeIf { it.startsWith(VIDEO_REPRESENTATION) }?.removePrefix(VIDEO_REPRESENTATION)?.toIntOrNull()

/**
 * Describes a stream of mp4 segments for DASH. It is complete from the beginning, although the segments are converted
 * when a player needs them. Video and audio are listed separately, as most players can't read them from one segment.
 *
 * @param sizes all that the player can change between, only different when the video is encoded.
 * @param start the one that is prepared, listed first.
 * @param header of [start].
 * @param audio describes the only track in the segments.
 * @param subtitles only text.
 */
internal fun createDashManifest(
    token: String,
    sizes: List<StreamPlan>,
    start: StreamPlan,
    header: Mp4Header?,
    audio: AudioTrack?,
    subtitles: List<SubtitleTrack>,
): String =
    buildString {
        val longest = start.segmentStarts.indices.maxOf(start::segmentDuration)
        appendLine("<?xml version=\"1.0\" encoding=\"UTF-8\"?>")
        appendLine(
            "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" profiles=\"urn:mpeg:dash:profile:isoff-main:2011\" type=\"static\" " +
                "mediaPresentationDuration=\"${start.runtime.toIso()}\" minBufferTime=\"PT${ceil(longest.toDouble(SECONDS)).toInt()}S\">",
        )
        appendLine("<Period id=\"0\" start=\"PT0S\">")
        appendVideo(token, sizes, start, header)
        if (start.info.audio != null) appendAudio(token, start, header, audio)
        subtitles.forEachIndexed { index, track -> appendSubtitle(token, start, track, index) }
        appendLine("</Period>")
        appendLine("</MPD>")
    }

private fun StringBuilder.appendVideo(
    token: String,
    sizes: List<StreamPlan>,
    start: StreamPlan,
    header: Mp4Header?,
) {
    // Only encoded segments are known to begin without references to earlier ones.
    val access = if (start.encodesVideo) " startWithSAP=\"1\"" else ""
    appendLine("<AdaptationSet contentType=\"video\" mimeType=\"video/mp4\" segmentAlignment=\"true\"$access>")
    start.transferCharacteristics?.let { transfer ->
        appendProperty("SupplementalProperty", "${COLORS}ColourPrimaries", "9")
        appendProperty("SupplementalProperty", "${COLORS}TransferCharacteristics", "$transfer")
        appendProperty("SupplementalProperty", "${COLORS}MatrixCoefficients", "9")
    }
    appendProperty("Role", ROLES, "main")
    appendMp4Segments(token, start)
    (listOf(start) + (sizes - start)).forEach { plan ->
        // Of the other sizes, no header is there yet.
        val codec = if (sizes.size == 1) header?.findCodec(TrackKind.VIDEO) else plan.h264Codec ?: H264_OF_UNKNOWN_LEVEL
        val size = plan.deliveredSize
        val attributes = listOfNotNull(
            "id=\"$VIDEO_REPRESENTATION${sizes.indexOf(plan)}\"",
            "bandwidth=\"${plan.videoBandwidth}\"",
            codec?.let { "codecs=\"$it\"" },
            size?.let { (width, height) -> "width=\"$width\" height=\"$height\"" },
            plan.frameRate?.let { "frameRate=\"${it.toFraction()}\"" },
        )
        appendLine("<Representation ${attributes.joinToString(" ")}/>")
    }
    appendLine("</AdaptationSet>")
}

private fun StringBuilder.appendAudio(
    token: String,
    plan: StreamPlan,
    header: Mp4Header?,
    track: AudioTrack?,
) {
    val language = track?.language.toLanguageAttribute()
    appendLine("<AdaptationSet contentType=\"audio\" mimeType=\"audio/mp4\" segmentAlignment=\"true\"$language>")
    val channels = if (plan.copyAudio) plan.info.audio?.channels else plan.audioOutput.channels
    if (channels != null) appendProperty("AudioChannelConfiguration", CHANNELS, "$channels")
    track?.let { appendLine("<Label>${it.label.escapeXml()}</Label>") }
    if (track?.isAudioDescription == true) appendProperty("Accessibility", ROLES, "description")
    appendProperty("Role", ROLES, if (track?.isCommentary == true) "commentary" else "main")
    appendMp4Segments(token, plan)
    val codec = header?.findCodec(TrackKind.AUDIO)?.let { " codecs=\"$it\"" }.orEmpty()
    appendLine("<Representation id=\"$AUDIO_REPRESENTATION\" bandwidth=\"${plan.audioBitrate}\"$codec/>")
    appendLine("</AdaptationSet>")
}

/** In the same segments as those of HLS, so that they are found before the whole file was read. */
private fun StringBuilder.appendSubtitle(
    token: String,
    plan: StreamPlan,
    track: SubtitleTrack,
    index: Int,
) {
    appendLine("<AdaptationSet contentType=\"text\" mimeType=\"text/vtt\"${track.language.toLanguageAttribute()}>")
    appendLine("<Label>${track.label.escapeXml()}</Label>")
    val role = when {
        track.isForced -> "forced-subtitle"
        track.isCommentary -> "commentary"
        track.isHearingImpaired -> "caption"
        else -> "subtitle"
    }
    appendProperty("Role", ROLES, role)
    appendSegments(plan, "media=\"subtitles/${track.id.escapeXml()}/\$Number\$.vtt?token=$token\"")
    appendLine("<Representation id=\"subtitle-$index\" bandwidth=\"$SUBTITLE_BITRATE\"/>")
    appendLine("</AdaptationSet>")
}

private fun StringBuilder.appendMp4Segments(
    token: String,
    plan: StreamPlan,
) {
    val path = "\$RepresentationID\$"
    appendSegments(plan, "initialization=\"$path/init.mp4?token=$token\" media=\"$path/\$Number\$.mp4?token=$token\"")
}

private fun StringBuilder.appendSegments(
    plan: StreamPlan,
    urls: String,
) {
    appendLine("<SegmentTemplate timescale=\"1000\" startNumber=\"0\" $urls>")
    appendLine("<SegmentTimeline>")
    val times = (plan.segmentStarts + plan.runtime).map(Duration::inWholeMilliseconds)
    val durations = times.zipWithNext { start, end -> end - start }
    var index = 0
    while (index < durations.size) {
        val repeats = durations.drop(index + 1).takeWhile { it == durations[index] }.size
        val repeat = if (repeats > 0) " r=\"$repeats\"" else ""
        appendLine("<S t=\"${times[index]}\" d=\"${durations[index]}\"$repeat/>")
        index += repeats + 1
    }
    appendLine("</SegmentTimeline>")
    appendLine("</SegmentTemplate>")
}

private fun StringBuilder.appendProperty(
    name: String,
    scheme: String,
    value: String,
) {
    appendLine("<$name schemeIdUri=\"$scheme\" value=\"$value\"/>")
}

/** How HDR is stored, null for everything else. Dolby Vision without another layer has no number. */
private val StreamPlan.transferCharacteristics: Int?
    get() {
        val video = info.video?.takeIf { copyVideo || videoTarget == VideoTarget.HEVC_HDR10 } ?: return null
        return when (video.dynamicRange) {
            DynamicRange.HDR10 -> 16
            DynamicRange.HLG -> 18
            DynamicRange.SDR, DynamicRange.DOLBY_VISION -> null
        }
    }

private val StreamPlan.deliveredSize: Pair<Int, Int>?
    get() {
        if (encodesVideo) return frameSize?.run { width to height }
        return info.video?.run { if (width == null || height == null) null else width to height }
    }

private val StreamPlan.videoBandwidth: Long
    get() = maxBitrate?.takeIf { encodesVideo }?.toLong() ?: info.video?.bitrate ?: info.bitrate ?: UNKNOWN_BITRATE

private fun String?.toLanguageAttribute(): String = languageTag(this)?.let { " lang=\"${it.escapeXml()}\"" }.orEmpty()

/** Titles of tracks can contain anything, also what XML has no way to write. */
private fun String.escapeXml(): String =
    buildString {
        this@escapeXml.forEach { char ->
            when {
                char == '&' -> append("&amp;")
                char == '<' -> append("&lt;")
                char == '>' -> append("&gt;")
                char == '"' -> append("&quot;")
                char.isISOControl() || char == '\uFFFE' || char == '\uFFFF' -> append(' ')
                else -> append(char)
            }
        }
    }

private fun Duration.toIso(): String = "PT${inWholeMilliseconds / 1000}.${(inWholeMilliseconds % 1000).toString().padStart(3, '0')}S"

/** The rates of NTSC are only exact as a fraction. */
private fun Double.toFraction(): String {
    val rate = roundToInt()
    return when {
        abs(this - rate) < 0.001 -> "$rate"
        abs(this - rate * 1000 / 1001.0) < 0.005 -> "${rate * 1000}/1001"
        else -> "${(this * 1000).roundToLong()}/1000"
    }
}
