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

/** Systems without render nodes don't tell how many cards there are. */
private const val TRIED_DEVICES = 2

/**
 * Works with cards of all makers whose driver has the extensions for video, so it is only used when nothing else works.
 * Filters that change colors need libplacebo, as scale_vulkan only converts from RGB.
 */
internal class VulkanPlatform(
    private val findNodes: () -> List<RenderNode> = ::findRenderNodes,
) : HardwarePlatform {
    override val encoder = VideoEncoder.VULKAN

    override val decodedCodecs = setOf("h264", "hevc", "av1", "vp9")

    override val inspectedFilters = setOf("overlay_vulkan")

    override val isGeneric = true

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> =
        findNodes().map { it.toDevice("vulkan", "Vulkan") }.ifEmpty {
            List(TRIED_DEVICES) { index ->
                val id = "vulkan-$index"
                HardwareDevice(id = id, name = "Vulkan device $index", card = id, address = "$index", isFound = false)
            }
        }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> {
        val address = checkNotNull(context.device.address)
        // Vulkan has its own order of the cards, so the one that belongs to the render node is derived from it.
        val devices = if (address.startsWith("/")) listOf("drm=dr:$address", "vulkan=vk@dr") else listOf("vulkan=vk:$address")
        return devices.flatMap { listOf("-init_hw_device", it) } + listOf("-filter_hw_device", "vk")
    }

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String> =
        listOf("-hwaccel", "vulkan", "-hwaccel_device", "vk") +
            if (keepsSurfaces) listOf("-hwaccel_output_format", "vulkan") else emptyList()

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        if (context.ffmpeg.hasFilter("bwdif_vulkan")) listOf("bwdif_vulkan=mode=send_frame:deint=interlaced") else null

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? =
        when {
            bitDepth == 8 && context.ffmpeg.hasFilter("libplacebo") -> {
                HardwareFilters(listOf("libplacebo=w=${to.width}:h=${to.height}:format=nv12", "format=vulkan"), bitDepth)
            }

            // Never asked for when the original has 8 bits, so the format stays the same.
            bitDepth > 8 && context.ffmpeg.hasFilter("scale_vulkan") -> {
                HardwareFilters(halve(from, to).map { "scale_vulkan=w=${it.width}:h=${it.height}" }, bitDepth)
            }

            else -> {
                null
            }
        }

    /** The filter only looks at four pixels, so it would skip some when the size is reduced by more than half at once. */
    private fun halve(
        from: FrameSize,
        to: FrameSize,
    ): List<FrameSize> =
        generateSequence(to) { FrameSize(it.width * 2, it.height * 2) }
            .takeWhile { it == to || (it.width < from.width && it.height < from.height) }
            .toList()
            .reversed()

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        if (!context.ffmpeg.hasFilter("libplacebo")) return null
        val colors = "colorspace=bt709:color_primaries=bt709:color_trc=bt709:range=tv"
        // Detecting the peak would change the brightness with every scene, and start anew with every segment after seeking.
        return listOf("libplacebo=format=nv12:$colors:tonemapping=bt.2390:peak_detect=0", "format=vulkan")
    }

    /** Without a patch of Jellyfin, the filter drops all pictures while there is no subtitle. */
    override fun overlay(context: HardwareContext): HardwareOverlay? {
        val ffmpeg = context.ffmpeg
        if (!ffmpeg.hasOption("overlay_vulkan", "repeatlast") || !ffmpeg.hasFilter("libplacebo")) return null
        if (!ffmpeg.hasFilter("scale_vulkan")) return null
        return HardwareOverlay(
            subtitleFilters = listOf("format=bgra", "hwupload"),
            // Both videos need the same format, and only RGB has transparency here.
            videoFilters = listOf("libplacebo=format=bgra:range=pc:apply_dolbyvision=0", "format=vulkan"),
            filter = listOf(
                "overlay_vulkan=eof_action=pass:repeatlast=0",
                // Has to be known for the way back, and many files don't tell it.
                "setparams=colorspace=bt709",
                "scale_vulkan=format=nv12:out_range=tv",
            ).joinToString(","),
        )
    }
}
