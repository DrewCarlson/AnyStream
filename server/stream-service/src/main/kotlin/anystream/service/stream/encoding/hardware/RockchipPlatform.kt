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
import anystream.service.stream.encoding.VideoEncoder
import java.nio.file.Path
import kotlin.io.path.exists

/** The scaler makes pictures at most 8 times smaller at once, older ones also 16 times. */
private const val MAX_REDUCTION = 8

/** To the graphics card and back without copying. Its filters write into pictures that the encoder can read. */
private const val TO_OPENCL = "hwmap=derive_device=opencl"
private val FROM_OPENCL = listOf("hwmap=derive_device=rkmpp:reverse=1", "format=drm_prime")

/**
 * The chips of many small boards, like the RK3588. Everything but the codecs is a patch of Jellyfin, where MPP encodes and
 * decodes, RGA scales, and OpenCL needs the driver of the Mali graphics card. The options are those of its patches
 * 0007, 0042 and 0069. The encoder of the original FFmpeg ignores forced keyframes, so it isn't used.
 *
 * @param service the driver of MPP, only Linux of Rockchip has it.
 */
internal class RockchipPlatform(
    private val service: Path = Path.of("/dev/mpp_service"),
) : HardwarePlatform {
    override val encoder = VideoEncoder.ROCKCHIP

    override val decodedCodecs = setOf("h264", "hevc", "av1", "vp9", "mpeg2video")

    /** The decoder deinterlaces by itself where it can, which may return a picture for each field, and loses their order. */
    override val keepsFieldOrder = false

    override val inspectedFilters = setOf(OPENCL_TONE_MAP)

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> =
        if (service.exists()) {
            listOf(HardwareDevice(id = "rkmpp", name = "Rockchip", card = "rkmpp", address = service.toString()))
        } else {
            emptyList()
        }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> = listOf("-init_hw_device", "rkmpp=rk", "-filter_hw_device", "rk")

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String> = listOf("-hwaccel", "rkmpp") + if (keepsSurfaces) listOf("-hwaccel_output_format", "drm_prime") else emptyList()

    /** The decoder packs 10 bits without gaps, which is another format than the one that is expected in the memory. */
    override fun downloadFilters(
        context: HardwareContext,
        bitDepth: Int,
    ): List<String> = (if (bitDepth > 8) listOf("scale_rkrga=format=p010") else emptyList()) + super.downloadFilters(context, bitDepth)

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        if (context.ffmpeg.hasFilter("bwdif_opencl")) {
            listOf(TO_OPENCL, "bwdif_opencl=mode=send_frame:deint=interlaced") + FROM_OPENCL
        } else {
            null
        }

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? {
        if (!context.ffmpeg.hasFilter("scale_rkrga")) return null
        val isFar = from.width > to.width * MAX_REDUCTION || from.height > to.height * MAX_REDUCTION
        // The driver writes broken pictures when it makes p010 much smaller, Jellyfin uses the packed format for the same reason.
        val firstPass = scale(FrameSize(to.width * 2, to.height * 2), if (bitDepth > 8) "nv15" else "nv12").takeIf { isFar }
        return HardwareFilters(listOfNotNull(firstPass, scale(to, if (bitDepth > 8) "p010" else "nv12")), bitDepth)
    }

    /** Keeps the shape of the original by default, which can be another size than the planned one. */
    private fun scale(
        size: FrameSize,
        format: String,
    ) = "scale_rkrga=w=${size.width}:h=${size.height}:format=$format:force_original_aspect_ratio=disable"

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? = context.ffmpeg.createOpenClToneMap(range)?.let { listOf(TO_OPENCL, it) + FROM_OPENCL }

    override fun overlay(context: HardwareContext): HardwareOverlay? =
        if (context.ffmpeg.hasFilter("overlay_rkrga")) {
            HardwareOverlay(
                subtitleFilters = listOf("format=bgra", "hwupload"),
                filter = "overlay_rkrga=eof_action=pass:repeatlast=0:format=nv12",
            )
        } else {
            null
        }
}
