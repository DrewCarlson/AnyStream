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
import anystream.service.stream.encoding.VideoTarget
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.io.path.readText

/** Without this extension of Vulkan, which cards before Vega don't have, pictures can only be shared in another way. */
private const val FORMAT_MODIFIERS = "VK_EXT_image_drm_format_modifier"

/** The filters for them run on Vulkan. */
private val VULKAN_STEPS = setOf(HardwareStep.TONE_MAP, HardwareStep.OVERLAY)

/** How busy the video unit and the rest of the card are, in percent. Not every card and kernel has both. */
private val LOAD_FILES = listOf("vcn_busy_percent", "gpu_busy_percent")

/** Converts colors only. Vulkan has no nv12 that VAAPI could read, and libplacebo writes RGB with the full range. */
private const val TO_RGB = "libplacebo=upscaler=none:downscaler=none:format=bgra"

/** Back to what the encoder needs, which also removes an offset from the surface that it can't handle. */
private val VULKAN_TO_NV12 = listOf(
    "hwmap=derive_device=vaapi",
    "format=vaapi",
    "scale_vaapi=format=nv12:out_color_matrix=bt709:out_range=tv",
)

/**
 * VAAPI for the cards of AMD on Linux, which [others] is used for except for the following, and for all other cards.
 *
 * The driver of AMD scales and deinterlaces, but its tone mapping and overlay filters don't work. Those run on Vulkan, which
 * uses the same pictures without a copy. All steps take and return VAAPI surfaces.
 */
internal class AmdVaapiPlatform(
    private val others: HardwarePlatform,
    private val findNodes: () -> List<RenderNode> = ::findRenderNodes,
) : HardwarePlatform by others {
    override val inspectedFilters: Set<String> = others.inspectedFilters + "overlay_vulkan"

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> =
        findNodes()
            .filter { it.maker == AMD }
            .map { it.toDevice("vaapi", "VAAPI") }
            .map { it.copy(driver = ffmpeg.readDriver(it)) } + others.findDevices(ffmpeg)

    private suspend fun FFmpegRunner.readDriver(device: HardwareDevice): String? {
        val output = open(device.openAll(), logLevel = "verbose").output
        val name = VAAPI_DRIVER.find(output)?.groupValues?.get(1)
        return listOfNotNull(name, FORMAT_MODIFIERS.takeIf { it in output }).joinToString().ifEmpty { null }
    }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> =
        if (context.isAmd && steps.any { it in VULKAN_STEPS }) {
            context.device.openAll() + listOf("-filter_hw_device", "vk")
        } else {
            others.deviceArguments(context, steps)
        }

    /** VAAPI and Vulkan only share pictures when both were opened from the same node. */
    private fun HardwareDevice.openAll(): List<String> =
        listOf("drm=dr:$address", "vaapi=va@dr", "vulkan=vk@dr").flatMap { listOf("-init_hw_device", it) }

    /** Filters may have the Vulkan device, from which ffmpeg finds the one of VAAPI. */
    override fun uploadFilters(
        context: HardwareContext,
        bitDepth: Int,
    ): List<String> =
        if (context.isAmd) {
            listOf("format=${surfaceFormat(bitDepth)}", "hwupload=derive_device=vaapi")
        } else {
            others.uploadFilters(context, bitDepth)
        }

    override fun encoderUploadFilters(
        context: HardwareContext,
        target: VideoTarget,
    ): List<String> = if (context.isAmd) uploadFilters(context, target.bitDepth) else others.encoderUploadFilters(context, target)

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        if (context.isAmd) {
            listOf("deinterlace_vaapi=mode=motion_adaptive:rate=frame:auto=1").takeIf { context.ffmpeg.hasFilter("deinterlace_vaapi") }
        } else {
            others.deinterlaceFilters(context)
        }

    /** Also uses the dynamic metadata of Dolby Vision, with and without a base layer. */
    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        if (!context.isAmd) return others.toneMapFilters(context, range)
        val toVulkan = context.createVulkanFilters() ?: return null
        val colors = "tonemapping=bt.2390:peak_detect=0:color_primaries=bt709:color_trc=bt709:colorspace=bt709:range=pc"
        return toVulkan + listOf("$TO_RGB:$colors", "format=vulkan") + VULKAN_TO_NV12
    }

    override fun overlay(context: HardwareContext): HardwareOverlay? {
        if (!context.isAmd) return others.overlay(context)
        val toVulkan = context.createVulkanFilters() ?: return null
        // The filter of other builds drops the video while there is no subtitle.
        if (!context.ffmpeg.hasOption("overlay_vulkan", "repeatlast")) return null
        return HardwareOverlay(
            subtitleFilters = listOf("format=bgra", "hwupload=derive_device=vulkan", "format=vulkan"),
            filter = (listOf("overlay_vulkan=eof_action=pass:repeatlast=0") + VULKAN_TO_NV12).joinToString(","),
            videoFilters = toVulkan + listOf("$TO_RGB:colorspace=bt709:range=pc", "format=vulkan"),
        )
    }

    /** Gives libplacebo pictures that it can read. Null when this ffmpeg doesn't have it. */
    private fun HardwareContext.createVulkanFilters(): List<String>? {
        if (!ffmpeg.hasFilter("libplacebo") || !ffmpeg.hasFilter("scale_vaapi")) return null
        val shared = listOf("hwmap=derive_device=drm", "format=drm_prime")
        if (FORMAT_MODIFIERS in device.driver.orEmpty()) return shared
        // libplacebo can't use the shared picture itself then, so it gets a copy.
        return (shared + listOf("hwmap=derive_device=vulkan", "format=vulkan", "scale_vulkan")).takeIf { ffmpeg.hasFilter("scale_vulkan") }
    }

    /** The driver writes other headers for HEVC than ffmpeg, so those of the video have to be used. Jellyfin corrects ffmpeg. */
    override fun encoderArguments(
        context: HardwareContext,
        maxBitrate: Int,
        target: VideoTarget,
    ): List<String> {
        val needsHeaders = context.isAmd && target.codec == "hevc" && !context.ffmpeg.isFromJellyfin
        return others.encoderArguments(context, maxBitrate, target) +
            if (needsHeaders) listOf("-flags:v", "-global_header", "-bsf:v", "extract_extradata=remove=0") else emptyList()
    }

    override suspend fun readLoad(device: HardwareDevice): Float? {
        if (device.maker != AMD) return others.readLoad(device)
        val directory = Path.of("/sys/class/drm", Path.of(device.card).name, "device")
        return LOAD_FILES
            .mapNotNull { file ->
                runCatching {
                    directory
                        .resolve(file)
                        .readText()
                        .trim()
                        .toFloat() / 100
                }.getOrNull()
            }.maxOrNull()
    }
}

private val HardwareContext.isAmd: Boolean get() = device.maker == AMD
