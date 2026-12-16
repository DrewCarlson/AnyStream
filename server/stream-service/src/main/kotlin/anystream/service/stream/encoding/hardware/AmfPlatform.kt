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
package anystream.service.stream.encoding.hardware

import anystream.models.DynamicRange
import anystream.models.HardwareStep
import anystream.service.stream.IS_WINDOWS
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.VideoEncoder

private const val OPEN_DEVICE = "-init_hw_device"
private val STEPS_WITHOUT_FILTERS = setOf(HardwareStep.DECODE, HardwareStep.ENCODE)

/** What the filters run on, which are all from the same interface. */
private enum class AmfFilterDevice {
    /** Only in the ffmpeg of Jellyfin, for everything. */
    OPENCL,

    /** Since FFmpeg 8, only scales. */
    AMF,
}

/**
 * The cards of AMD on Windows. Pictures are Direct3D 11 surfaces between all steps, or surfaces of AMF after its own filter,
 * which it takes as well.
 */
internal class AmfPlatform(
    private val isWindows: Boolean = IS_WINDOWS,
) : HardwarePlatform {
    override val encoder: VideoEncoder = VideoEncoder.AMF

    override val decodedCodecs: Set<String> = DECODED_CODECS

    override val inspectedFilters: Set<String> = setOf(OPENCL_TONE_MAP)

    /** Linux only has AMF with a driver that few people install, and VAAPI does the same there. */
    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> =
        if (isWindows) listOf(HardwareDevice(id = "amf", name = "AMD (AMF)", card = "amf", isFound = false)) else emptyList()

    /** The number is the one of AMD, as the first card can be of another maker. */
    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> {
        val filterDevice = context.filterDevice.takeIf { (steps - STEPS_WITHOUT_FILTERS).isNotEmpty() }
        return listOf(OPEN_DEVICE, "d3d11va=dx11:,vendor_id=0x1002") + when (filterDevice) {
            AmfFilterDevice.OPENCL -> listOf(OPEN_DEVICE, "opencl=ocl@dx11", "-filter_hw_device", "ocl")
            AmfFilterDevice.AMF -> listOf(OPEN_DEVICE, "amf=amf@dx11", "-filter_hw_device", "amf")
            null -> emptyList()
        }
    }

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String>? {
        // After seeking in files with open GOPs, the driver needs a new decoder. Only Jellyfin's ffmpeg creates it.
        if (codec == "h264" && !context.ffmpeg.isFromJellyfin) return null
        // The number of surfaces is fixed, and the encoder keeps up to 16 of them.
        val surfaces = if (keepsSurfaces) listOf("-hwaccel_output_format", "d3d11", "-extra_hw_frames", "16") else emptyList()
        return listOf("-hwaccel", "d3d11va", "-hwaccel_device", "dx11") + surfaces
    }

    /** OpenCL can only use surfaces from a pool with a fixed size. */
    override fun uploadFilters(
        context: HardwareContext,
        bitDepth: Int,
    ): List<String> =
        if (context.filterDevice == AmfFilterDevice.AMF) {
            super.uploadFilters(context, bitDepth)
        } else {
            listOf("format=${surfaceFormat(bitDepth)}", "hwupload=derive_device=d3d11va:extra_hw_frames=24", "format=d3d11")
        }

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        if (context.filterDevice == AmfFilterDevice.OPENCL && context.ffmpeg.hasFilter("bwdif_opencl")) {
            runOnOpenCl("bwdif_opencl=mode=send_frame:deint=interlaced")
        } else {
            null
        }

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? {
        val options = "w=${to.width}:h=${to.height}:format=${surfaceFormat(bitDepth)}"
        val filters = when (context.filterDevice) {
            AmfFilterDevice.OPENCL -> runOnOpenCl("scale_opencl=$options")
            AmfFilterDevice.AMF -> listOf("vpp_amf=$options")
            null -> null
        }
        return filters?.let { HardwareFilters(it, bitDepth) }
    }

    /** Also uses the dynamic metadata of Dolby Vision, with and without a base layer. */
    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? =
        if (context.filterDevice == AmfFilterDevice.OPENCL) {
            context.ffmpeg.createOpenClToneMap(range)?.let(::runOnOpenCl)
        } else {
            null
        }

    override fun overlay(context: HardwareContext): HardwareOverlay? {
        if (context.filterDevice != AmfFilterDevice.OPENCL || !context.ffmpeg.hasFilter("overlay_opencl")) return null
        return HardwareOverlay(
            subtitleFilters = listOf("format=yuva420p", "hwupload=derive_device=opencl"),
            filter = (listOf("overlay_opencl=eof_action=pass:repeatlast=0") + OPENCL_TO_D3D11).joinToString(","),
            videoFilters = listOf(D3D11_TO_OPENCL),
        )
    }

    private fun runOnOpenCl(filter: String): List<String> = listOf(D3D11_TO_OPENCL, filter) + OPENCL_TO_D3D11

    /** Mapping the surfaces to OpenCL also needs changes of Jellyfin, which this filter is only found with. */
    private val HardwareContext.filterDevice: AmfFilterDevice?
        get() = when {
            ffmpeg.hasFilter("scale_opencl") -> AmfFilterDevice.OPENCL
            ffmpeg.hasFilter("vpp_amf") -> AmfFilterDevice.AMF
            else -> null
        }

    private companion object {
        const val D3D11_TO_OPENCL = "hwmap=derive_device=opencl:mode=read"

        /** Reversed, as OpenCL can write to a surface of Direct3D but not create one. */
        val OPENCL_TO_D3D11 = listOf("hwmap=derive_device=d3d11va:mode=write:reverse=1", "format=d3d11")
    }
}
