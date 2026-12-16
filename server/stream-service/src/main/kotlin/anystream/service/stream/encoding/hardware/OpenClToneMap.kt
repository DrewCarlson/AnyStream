/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.service.stream.encoding.hardware

import anystream.models.DynamicRange

/** In [HardwareDevice.interfaces] when the card can use its pictures with OpenCL without copying them. */
internal const val OPENCL = "OpenCL"

/** For [HardwarePlatform.inspectedFilters]. */
internal const val OPENCL_TONE_MAP = "tonemap_opencl"

/** The peak of 1000 nits is used for all files, others would change how bright white is. */
private const val PQ_CURVE = "tonemap=bt2390:peak=100"

/**
 * For the filters of Jellyfin. They show HLG as if its peak had 291 nits, which makes white too dark. This curve brings it to
 * 81% of the signal, the software has 84%.
 */
internal const val HLG_CURVE = "tonemap=reinhard:param=0.714:peak=29.1"

/**
 * The filter that converts HDR with OpenCL, for pictures that are there already.
 *
 * Null without the ffmpeg of Jellyfin. The original filter adapts to the average brightness of each scene, which makes white
 * grey in bright ones.
 */
internal fun FFmpegBuild.createOpenClToneMap(range: DynamicRange): String? {
    if (!hasOption(OPENCL_TONE_MAP, "apply_dovi")) return null
    val curve = when (range) {
        DynamicRange.SDR -> return null

        // The base layer is complete, and the software ignores the rest, too.
        DynamicRange.HDR10 -> "$PQ_CURVE:apply_dovi=0"

        DynamicRange.HLG -> "$HLG_CURVE:tonemap_mode=max:apply_dovi=0"

        DynamicRange.DOLBY_VISION -> PQ_CURVE
    }
    return "$OPENCL_TONE_MAP=format=nv12:p=bt709:t=bt709:m=bt709:r=tv:$curve"
}

/** Converts HDR with OpenCL without a copy, for pictures that ffmpeg calls [surfaces]. */
internal fun HardwareContext.mapToOpenCl(
    range: DynamicRange,
    surfaces: String,
): List<String>? {
    if (OPENCL !in device.interfaces) return null
    val toneMap = ffmpeg.createOpenClToneMap(range) ?: return null
    return listOf(
        "hwmap=derive_device=opencl:mode=read",
        toneMap,
        "hwmap=derive_device=$surfaces:mode=write:reverse=1",
        "format=$surfaces",
    )
}
