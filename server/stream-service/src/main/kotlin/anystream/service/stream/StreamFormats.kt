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

import anystream.models.ClientCapabilities
import anystream.models.PlayableFormat
import anystream.models.PlaybackRequest
import anystream.models.StreamFormat

/** Playlists of copied video don't name its codec, most players know at least these without it. */
private val HLS_VIDEO = setOf("h264", "hevc")
private val DASH_VIDEO = HLS_VIDEO + setOf("vp9", "av1")
private val HLS_AUDIO = setOf("aac", "ac3", "eac3", "eac3_joc")
private val DASH_AUDIO = HLS_AUDIO + "opus"

/** Video that segments can contain unchanged. */
internal val StreamFormat.copyableVideo: Set<String> get() = if (this == StreamFormat.DASH) DASH_VIDEO else HLS_VIDEO

/** Audio that can be copied into the segments of every client that supports the codec. */
internal val StreamFormat.copyableAudio: Set<String> get() = if (this == StreamFormat.DASH) DASH_AUDIO else HLS_AUDIO

/** Of segments with [videoCodec]. */
internal fun StreamFormat.containerOf(videoCodec: String): String = if (this == StreamFormat.HLS && videoCodec == "h264") "ts" else "fmp4"

internal fun ClientCapabilities.playableIn(format: StreamFormat): List<PlayableFormat> = if (format == StreamFormat.DASH) dash else hls

/** The format that a stream of [info] has to have, null when both are possible and the client doesn't care. */
internal fun PlaybackRequest.findStreamFormat(info: MediaInfo): StreamFormat? =
    if (info.video == null || capabilities?.dash.isNullOrEmpty()) StreamFormat.HLS else streamFormat

/** Whether this keeps a track that [other] has to encode, without encoding the video. */
internal fun PlaybackChoice.keepsMoreThan(other: PlaybackChoice): Boolean =
    copyVideo && (!other.copyVideo || (copyAudio && !other.copyAudio))
