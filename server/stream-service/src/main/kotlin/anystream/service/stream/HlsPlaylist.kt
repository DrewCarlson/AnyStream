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

import anystream.models.DynamicRange
import anystream.models.SubtitleTrack
import anystream.models.languageTag
import anystream.service.stream.encoding.VideoTarget
import java.util.Locale
import kotlin.math.ceil
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.DurationUnit.SECONDS

/** What ffmpeg adds to all timestamps in MPEG-TS. */
internal val MPEG_TS_OFFSET = 1_400.milliseconds

internal const val SUBTITLE_GROUP = "subtitles"

/** Only tells how much bandwidth is needed, there is nothing else to choose from. */
private const val UNKNOWN_BITRATE = 20_000_000L

/** The timestamp of the first moment in the segments. */
internal val StreamPlan.timestampOffset: Duration get() = if (isFmp4) ZERO else MPEG_TS_OFFSET

internal fun createHlsPlaylist(
    name: String,
    token: String,
    plan: StreamPlan,
): String =
    createPlaylist(
        plan = plan,
        version = if (plan.isFmp4) 7 else 3,
        header = "$token-$name-init.${plan.segmentExtension}".takeIf { plan.isFmp4 },
    ) { index -> "$token-$name-$index.${plan.segmentExtension}" }

/** The segments of a subtitle are as long as those of the video. */
internal fun createSubtitlePlaylist(
    token: String,
    plan: StreamPlan,
): String = createPlaylist(plan, version = 3) { index -> "$index.vtt?token=$token" }

private fun createPlaylist(
    plan: StreamPlan,
    version: Int,
    header: String? = null,
    segmentUrl: (index: Int) -> String,
): String {
    val durations = plan.segmentStarts.indices.map(plan::segmentDuration)
    return buildString {
        appendLine("#EXTM3U")
        appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        appendLine("#EXT-X-VERSION:$version")
        appendLine("#EXT-X-TARGETDURATION:${ceil(durations.max().toDouble(SECONDS)).toInt()}")
        appendLine("#EXT-X-MEDIA-SEQUENCE:0")
        if (header != null) appendLine("#EXT-X-MAP:URI=\"$header\"")
        durations.forEachIndexed { index, duration ->
            appendLine("#EXTINF:${duration.toExtInf()},")
            appendLine(segmentUrl(index))
        }
        appendLine("#EXT-X-ENDLIST")
    }
}

/**
 * Lists the stream together with its [subtitles], in the same order. The player decides when to show one of them.
 * Null when there are none, or when AVPlayer would refuse the stream because of what is missing in the description.
 *
 * @param subtitles only text.
 */
internal fun createMasterPlaylist(
    token: String,
    plan: StreamPlan,
    subtitles: List<SubtitleTrack>,
): String? {
    // Everything else that is encoded is SDR.
    val video = plan.info.video?.takeIf { plan.copyVideo || plan.videoTarget == VideoTarget.HEVC_HDR10 }
    if (subtitles.isEmpty() || video?.canBeDescribed == false) return null
    return buildString {
        appendLine("#EXTM3U")
        appendSubtitles(token, subtitles)
        val description = if (plan.usesEfficientCodec) {
            plan.describeEfficientCodec()
        } else {
            "BANDWIDTH=${(plan.maxBitrate?.toLong() ?: plan.info.bitrate ?: UNKNOWN_BITRATE) + plan.audioOutput.bitrate}"
        }
        val range = video?.hdrRange?.let { ",VIDEO-RANGE=$it,FRAME-RATE=${"%.3f".format(Locale.ROOT, plan.frameRate)}" }.orEmpty()
        appendLine("#EXT-X-STREAM-INF:$description,SUBTITLES=\"$SUBTITLE_GROUP\",CLOSED-CAPTIONS=NONE$range")
        // Without the size, efficient codecs get another playlist like this one.
        appendLine("playlist.m3u8?token=$token" + if (plan.usesEfficientCodec) "&size=0" else "")
    }
}

/** The entries that others refer to as [SUBTITLE_GROUP]. */
internal fun StringBuilder.appendSubtitles(
    token: String,
    subtitles: List<SubtitleTrack>,
) {
    val names = mutableSetOf<String>()
    subtitles.forEach { track ->
        val label = track.label.toQuotedString()
        // Players leave out those with the same name.
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) label else "$label $it" }.first(names::add)
        val language = languageTag(track.language)?.let { "LANGUAGE=\"$it\"," }.orEmpty()
        val url = "subtitles/${track.id}/playlist.m3u8?token=$token"
        // Otherwise the system could show them by itself, on top of those that the app draws.
        val selection = "DEFAULT=NO,AUTOSELECT=NO,FORCED=NO"
        appendLine("#EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID=\"$SUBTITLE_GROUP\",NAME=\"$name\",$language$selection,URI=\"$url\"")
    }
}

/** Whether a master playlist can contain it unchanged. HDR needs a known frame rate, and Dolby Vision its exact profile. */
internal val MediaInfo.VideoTrack.canBeDescribed: Boolean
    get() = dynamicRange == DynamicRange.SDR || (hdrRange != null && frameRate != null)

private val MediaInfo.VideoTrack.hdrRange: String?
    get() = when (dynamicRange) {
        DynamicRange.HDR10 -> "PQ"
        DynamicRange.HLG -> "HLG"
        DynamicRange.SDR, DynamicRange.DOLBY_VISION -> null
    }

/** Titles of tracks can contain anything. */
private fun String.toQuotedString(): String = replace('"', '\'').map { if (it.isISOControl()) ' ' else it }.joinToString("")

private fun Duration.toExtInf(): String = "%.3f".format(Locale.ROOT, toDouble(SECONDS))
