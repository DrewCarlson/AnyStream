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
package anystream.ui.video

import anystream.models.AudioFormat
import anystream.models.ClientCapabilities
import anystream.models.DynamicRange
import anystream.models.PlayableFormat
import anystream.models.VideoFormat

/** Only HLS so far, original files are not requested. */
internal fun avPlayerCapabilities(): ClientCapabilities {
    val dynamicRanges = DynamicRange.entries.toSet()
    val h264Profiles = setOf("Baseline", "Constrained Baseline", "Main", "High")
    val format = PlayableFormat(
        containers = setOf("ts", "fmp4"),
        video = listOf(
            VideoFormat("h264", profiles = h264Profiles, maxBitDepth = 8, dynamicRanges = dynamicRanges),
            VideoFormat("hevc", dynamicRanges = dynamicRanges),
        ),
        audio = listOf(AudioFormat("aac")),
    )
    return ClientCapabilities(hls = listOf(format))
}
