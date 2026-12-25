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

import anystream.models.StreamDetails

internal fun MediaInfo.describe() =
    StreamDetails(
        container = container,
        videoCodec = video?.codec,
        width = video?.width,
        height = video?.height,
        dynamicRange = video?.dynamicRange,
        audioCodec = audio?.codec,
        audioChannels = audio?.channels,
        bitrate = bitrate,
    )

/** What the player gets instead of the file. */
internal fun StreamPlan.describeOutput(): StreamDetails {
    val file = info.describe()
    val size = if (encodesVideo) frameSize else null
    return StreamDetails(
        container = format.name.lowercase(),
        videoCodec = if (encodesVideo) videoTarget.codec else file.videoCodec,
        width = size?.width ?: file.width,
        height = size?.height ?: file.height,
        dynamicRange = if (encodesVideo) videoTarget.dynamicRange else file.dynamicRange,
        audioCodec = if (info.audio == null || copyAudio) file.audioCodec else "aac",
        audioChannels = if (info.audio == null || copyAudio) file.audioChannels else audioOutput.channels,
        // What is copied needs as much as in the file, which isn't known exactly.
        bitrate = when {
            encodesVideo -> maxBitrate?.let { it + audioBitrate }
            info.video == null && !copyAudio -> audioBitrate
            else -> null
        },
    )
}
