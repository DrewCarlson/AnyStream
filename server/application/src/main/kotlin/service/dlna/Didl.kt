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
package anystream.service.dlna

import anystream.models.MediaLink
import anystream.models.MediaType
import anystream.models.StreamEncoding
import anystream.models.StreamEncodingType
import anystream.models.UserStreamLimits
import anystream.models.VideoLimit
import anystream.models.fileExtension
import anystream.models.isDisc
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import java.util.Locale
import kotlin.time.Duration
import kotlin.time.DurationUnit.SECONDS

private const val DIDL_START =
    "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\" xmlns:dc=\"http://purl.org/dc/elements/1.1/\" " +
        "xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\" xmlns:dlna=\"urn:schemas-dlna-org:metadata-1-0/\" " +
        "xmlns:sec=\"http://www.sec.co.kr/\" xmlns:pv=\"http://www.pv.com/pvns/\">"
private const val DLNA_FLAGS = "01700000000000000000000000000000"

/** TVs can ask for a range of bytes. */
internal const val ORIGINAL_FEATURES = "DLNA.ORG_OP=01;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=$DLNA_FLAGS"

/** Nobody knows how many bytes it will have, so TVs can only ask for a time. */
internal const val CONVERTED_FEATURES = "DLNA.ORG_OP=10;DLNA.ORG_CI=1;DLNA.ORG_FLAGS=$DLNA_FLAGS"

internal const val CONVERTED_TYPE = "video/mpeg"

/** The most that TVs get converted. */
internal const val CONVERTED_LEVEL = 41
internal val CONVERTED_LIMIT = VideoLimit(1920, 1080, 60)

internal const val SUBTITLE_TYPE = "text/srt"

/** The files that are offered as they are. */
private val ORIGINAL_TYPES = mapOf(
    "mp4" to "video/mp4",
    "m4v" to "video/mp4",
    "mov" to "video/quicktime",
    "mkv" to "video/x-matroska",
    "webm" to "video/webm",
    "avi" to "video/x-msvideo",
    "ts" to "video/mpeg",
    "m2ts" to "video/vnd.dlna.mpeg-tts",
    "mts" to "video/vnd.dlna.mpeg-tts",
)

/** What most TVs without an app can play themselves. */
private val COMMON_EXTENSIONS = setOf("mp4", "m4v", "mkv", "avi", "ts")
private val COMMON_VIDEO = setOf("h264", "mpeg4", "mpeg2video")
private val COMMON_AUDIO = setOf("aac", "ac3", "eac3", "mp3")
private val COMMON_PIXELS = setOf("yuv420p", "yuvj420p")
private const val FULL_HD_WIDTH = 1920

/** Of formats with more than 8 bits, like `yuv420p10le`. */
private val DEEP_PIXELS = Regex("\\d+[lb]e$")

/** Null for files that are only offered converted. */
internal val MediaLink.originalType: String? get() = if (isDisc) null else ORIGINAL_TYPES[fileExtension?.lowercase()]

/** All formats that a TV can get. */
internal val PROTOCOLS: String =
    (ORIGINAL_TYPES.values.distinct().map { "http-get:*:$it:*" } + "http-get:*:image/jpeg:*").joinToString(",")

/** @param baseUrl where the TV finds the files of this server. */
internal fun createDidl(
    objects: List<DlnaObject>,
    baseUrl: String,
    limits: UserStreamLimits,
): String =
    buildString {
        append(DIDL_START)
        objects.forEach { entry ->
            when (entry) {
                is DlnaFolder -> appendFolder(entry, baseUrl)
                is DlnaVideo -> appendVideo(entry, baseUrl, limits)
            }
        }
        append("</DIDL-Lite>")
    }

private fun StringBuilder.appendFolder(
    folder: DlnaFolder,
    baseUrl: String,
) {
    val searchable = if (folder.isSearchable) 1 else 0
    append("<container id=\"${escapeXml(folder.id)}\" parentID=\"${escapeXml(folder.parentId)}\" ")
    append("restricted=\"1\" searchable=\"$searchable\">")
    appendDescription(folder, FOLDER_CLASS, baseUrl)
    append("</container>")
}

private fun StringBuilder.appendVideo(
    video: DlnaVideo,
    baseUrl: String,
    limits: UserStreamLimits,
) {
    val isMovie = video.metadata.mediaType == MediaType.MOVIE
    append("<item id=\"${escapeXml(video.id)}\" parentID=\"${escapeXml(video.parentId)}\" restricted=\"1\">")
    appendDescription(video, if (isMovie) MOVIE_CLASS else EPISODE_CLASS, baseUrl)
    val original = video.file.originalType?.takeIf { limits.allowsOriginal(video) }
    // Many TVs only look at the first one.
    if (original != null && video.isCommon) {
        appendOriginal(video, original, baseUrl)
        appendConverted(video, baseUrl, limits)
    } else {
        appendConverted(video, baseUrl, limits)
        if (original != null) appendOriginal(video, original, baseUrl)
    }
    if (video.hasSubtitles) {
        val url = "$baseUrl/subtitles/${video.file.id.value}.srt"
        appendElement("res", url, "protocolInfo" to "http-get:*:$SUBTITLE_TYPE:*")
        appendElement("sec:CaptionInfoEx", url, "sec:type" to "srt")
        appendElement("pv:subtitleFileUri", url)
    }
    append("</item>")
}

private fun StringBuilder.appendDescription(
    entry: DlnaObject,
    objectClass: String,
    baseUrl: String,
) {
    val metadata = entry.metadata
    appendElement("dc:title", entry.title)
    appendElement("upnp:class", objectClass)
    if (metadata == null) return
    appendElement("dc:date", metadata.firstAvailableAt?.toLocalDateTime(TimeZone.UTC)?.date)
    appendElement("dc:description", metadata.overview?.ifBlank { null })
    if (metadata.mediaType == MediaType.TV_EPISODE) {
        appendElement("upnp:episodeNumber", metadata.index)
        appendElement("upnp:episodeSeason", metadata.parentIndex)
    }
    appendElement("upnp:albumArtURI", "$baseUrl/images/${metadata.id.value}.jpg", "dlna:profileID" to "JPEG_TN")
}

private fun StringBuilder.appendOriginal(
    video: DlnaVideo,
    contentType: String,
    baseUrl: String,
) = appendElement(
    "res",
    "$baseUrl/files/${video.file.id.value}/video.${video.file.fileExtension?.lowercase()}",
    "protocolInfo" to "http-get:*:$contentType:$ORIGINAL_FEATURES",
    "size" to video.file.sizeBytes,
    "duration" to video.duration?.toDidlTime(),
    "resolution" to video.picture?.run { if (width != null && height != null) "${width}x$height" else null },
)

private fun StringBuilder.appendConverted(
    video: DlnaVideo,
    baseUrl: String,
    limits: UserStreamLimits,
) {
    // Everything else has to be encoded, H.264 that isn't too much for TVs may still be copied unless it is on a disc.
    val canCopy = video.isPrepared || (video.picture?.fitsConverted == true && !video.file.isDisc)
    if (!limits.allowsEncoding && !canCopy) return
    appendElement(
        "res",
        "$baseUrl/converted/${video.file.id.value}/video.ts",
        "protocolInfo" to "http-get:*:$CONVERTED_TYPE:$CONVERTED_FEATURES",
        "duration" to video.duration?.toDidlTime(),
    )
}

/** What isn't known counts as fine. */
private val StreamEncoding.fitsConverted: Boolean
    get() {
        val sides = listOfNotNull(width, height)
        val isTooLarge = sides.size == 2 && (sides.max() > CONVERTED_LIMIT.width || sides.min() > CONVERTED_LIMIT.height)
        val isDeep = pixFmt?.let(DEEP_PIXELS::containsMatchIn) == true
        return codecName == "h264" && !isTooLarge && !isDeep && (level ?: 0) <= CONVERTED_LEVEL
    }

private val DlnaVideo.picture: StreamEncoding? get() = streams.firstOrNull { it.type == StreamEncodingType.VIDEO }

/** Of the file, which can be another cut than the one that is known for the title. */
private val DlnaVideo.duration: Duration?
    get() = (streams.mapNotNull(StreamEncoding::duration).maxOrNull() ?: metadata.runtime)?.takeIf { it.isPositive() }

private val DlnaVideo.isCommon: Boolean
    get() {
        val sounds = streams.filter { it.type == StreamEncodingType.AUDIO }
        return file.fileExtension?.lowercase() in COMMON_EXTENSIONS &&
            picture?.run { codecName in COMMON_VIDEO && pixFmt in COMMON_PIXELS && (width ?: 0) <= FULL_HD_WIDTH } == true &&
            (sounds.isEmpty() || sounds.first().codecName in COMMON_AUDIO)
    }

private fun UserStreamLimits.allowsOriginal(video: DlnaVideo): Boolean {
    val most = maxBitrate ?: return true
    val size = video.file.sizeBytes ?: return false
    val seconds = video.duration?.toDouble(SECONDS) ?: return false
    return size * Byte.SIZE_BITS / seconds <= most
}

/** Like `1:02:03.450`. */
internal fun Duration.toDidlTime(): String =
    toComponents { hours, minutes, seconds, nanoseconds ->
        "%d:%02d:%02d.%03d".format(Locale.ROOT, hours, minutes, seconds, nanoseconds / 1_000_000)
    }
