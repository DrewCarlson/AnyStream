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
import anystream.models.HardwareStep
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoEncoder
import kotlinx.coroutines.Dispatchers.IO
import kotlinx.coroutines.withContext
import java.io.IOException

private const val TONE_MAP_FILTER = "tonemap_videotoolbox"

/**
 * The same curve as [ToneMapper], with white at 203 nits. The peak is counted in 10 nits. The filter cuts off everything
 * brighter than white when the parameter of the curve is set, even to its default of 0.3.
 */
private const val TONE_MAP = "$TONE_MAP_FILTER=format=nv12:p=bt709:t=bt709:m=bt709:r=tv:" +
    "tonemap=mobius:tonemap_mode=max:peak=400:desat=0"

/**
 * The filter for tone mapping makes HLG too dark, but this shows it like a display with 1000 nits. It only knows what the
 * decoder read from the video itself, setparams changes nothing for it.
 */
private const val HLG_TO_PQ = "scale_vt=format=p010le:color_matrix=bt2020nc:color_primaries=bt2020:color_transfer=smpte2084"

/**
 * All Macs. The filters for tone mapping, subtitles and deinterlacing are only in the ffmpeg of Jellyfin. The others can't
 * be replaced: scale_vt cuts off everything above 230 nits when it converts HDR10 and makes HLG too dark, and
 * yadif_videotoolbox crashes at the end of each video.
 */
internal class VideoToolboxPlatform : HardwarePlatform {
    override val encoder = VideoEncoder.VIDEO_TOOLBOX

    override val decodedCodecs = setOf("h264", "hevc", "vp9", "av1", "mpeg2video")

    override val inspectedFilters = setOf("scale_vt")

    /** VideoToolbox distributes the work by itself when a Mac has several encoders. */
    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> =
        listOf(
            HardwareDevice(
                id = "videotoolbox",
                name = "${readChipName() ?: "Apple"} (VideoToolbox)",
                card = "videotoolbox",
                driver = "macOS ${System.getProperty("os.version")}",
            ),
        )

    private suspend fun readChipName(): String? =
        withContext(IO) {
            try {
                val process = ProcessBuilder("/usr/sbin/sysctl", "-n", "machdep.cpu.brand_string").start()
                process.inputStream
                    .bufferedReader()
                    .readText()
                    .trim()
                    .ifEmpty { null }
            } catch (_: IOException) {
                null
            }
        }

    /** Decoders and encoders find it by themselves. */
    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> {
        val hasFilters = (steps - HardwareStep.DECODE - HardwareStep.ENCODE).isNotEmpty()
        return if (hasFilters) listOf("-init_hw_device", "videotoolbox=vt", "-filter_hw_device", "vt") else emptyList()
    }

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String> =
        listOf("-hwaccel", "videotoolbox") +
            if (keepsSurfaces) listOf("-hwaccel_output_format", "videotoolbox_vld") else emptyList()

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        listOf("bwdif_videotoolbox=mode=send_frame:deint=interlaced").takeIf { context.ffmpeg.hasFilter("bwdif_videotoolbox") }

    override fun convertsBitDepth(context: HardwareContext): Boolean = context.ffmpeg.hasOption("scale_vt", "format")

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? {
        if (!context.ffmpeg.hasFilter("scale_vt")) return null
        // Versions with this option fail without it.
        val format = if (convertsBitDepth(context)) ":format=${surfaceFormat(bitDepth)}" else ""
        return HardwareFilters(listOf("scale_vt=w=${to.width}:h=${to.height}$format"), bitDepth)
    }

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        if (!context.ffmpeg.hasFilter(TONE_MAP_FILTER)) return null
        return when (range) {
            DynamicRange.SDR -> null

            // The base layer looks right without the metadata of Dolby Vision, which doesn't fit to colors that were converted.
            DynamicRange.HDR10 -> listOf("$TONE_MAP:apply_dovi=0")

            DynamicRange.HLG -> listOf(HLG_TO_PQ, "$TONE_MAP:apply_dovi=0")

            DynamicRange.DOLBY_VISION -> listOf("$TONE_MAP:apply_dovi=1")
        }
    }

    override fun overlay(context: HardwareContext): HardwareOverlay? =
        HardwareOverlay(
            subtitleFilters = listOf("format=bgra", "hwupload"),
            filter = "overlay_videotoolbox=repeatlast=0",
        ).takeIf { context.ffmpeg.hasFilter("overlay_videotoolbox") }
}
