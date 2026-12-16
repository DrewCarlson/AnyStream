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
import anystream.service.stream.encoding.VideoTarget

internal val VAAPI_DRIVER = Regex("""VAAPI driver: (.+)\.$""", RegexOption.MULTILINE)

/** Opens nothing but the devices. */
internal suspend fun FFmpegRunner.open(
    deviceArguments: List<String>,
    logLevel: String = "error",
): FFmpegResult =
    run(
        listOf("-loglevel", logLevel) + deviceArguments +
            listOf("-f", "lavfi", "-i", "nullsrc=s=64x64", "-frames:v", "1", "-f", "null", "-"),
    )

/**
 * Decodes and filters with VAAPI, which the drivers of Intel and AMD for Linux have. The device is called `va`.
 *
 * What differs between them is decided by [HardwareDevice.maker], and [AmdVaapiPlatform] has the filters that only AMD needs.
 */
internal abstract class VaapiSurfacePlatform(
    private val findNodes: () -> List<RenderNode>,
) : HardwarePlatform {
    override val decodedCodecs: Set<String> = DECODED_CODECS

    override val inspectedFilters: Set<String> = setOf(OPENCL_TONE_MAP)

    /** Arc only encodes in this mode, which the drivers should choose by themselves. */
    override val hasLowPowerMode: Boolean = true

    /** Opens `va` for the render node with this [path]. */
    protected abstract fun openNode(path: String): List<String>

    protected abstract fun createDevice(node: RenderNode): HardwareDevice?

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> =
        findNodes().mapNotNull(::createDevice).map { device ->
            val open = openNode(device.node)
            val driver = VAAPI_DRIVER
                .find(ffmpeg.open(open, logLevel = "verbose").output)
                ?.groupValues
                ?.get(1)
            val hasOpenCl = driver != null && ffmpeg.open(open + listOf("-init_hw_device", "opencl=ocl@va")).problem == null
            device.copy(driver = driver, interfaces = if (hasOpenCl) setOf(OPENCL) else emptySet())
        }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> = openNode(context.device.node) + listOf("-filter_hw_device", "va")

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String> =
        listOf("-hwaccel", "vaapi", "-hwaccel_device", "va") +
            if (keepsSurfaces) listOf("-hwaccel_output_format", "vaapi") else emptyList()

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        listOf("deinterlace_vaapi=rate=frame:auto=1").takeIf { context.ffmpeg.hasFilter("deinterlace_vaapi") }

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? {
        if (!context.ffmpeg.hasFilter("scale_vaapi")) return null
        return HardwareFilters(listOf("scale_vaapi=w=${to.width}:h=${to.height}:format=${surfaceFormat(bitDepth)}"), bitDepth)
    }

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? = context.mapToOpenCl(range, surfaces = "vaapi") ?: createIntelToneMap(context, range)

    /** With the video processor of the chip. It would convert HLG as if it was HDR10, without an error. */
    private fun createIntelToneMap(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        val hasFilters = listOf("procamp_vaapi", "tonemap_vaapi").all(context.ffmpeg::hasFilter)
        if (!hasFilters || range != DynamicRange.HDR10 || context.device.maker != INTEL) return null
        // Jellyfin makes the video brighter by the same amount, as the result is too dark.
        return listOf("procamp_vaapi=b=16", "tonemap_vaapi=format=nv12:p=bt709:t=bt709:m=bt709")
    }

    override fun overlay(context: HardwareContext): HardwareOverlay? {
        if (!context.ffmpeg.hasFilter("overlay_vaapi")) return null
        // The original filter always expects colors that were multiplied with their opacity, the one of Jellyfin accepts both.
        return HardwareOverlay(
            subtitleFilters = listOf("format=gbrap", "premultiply=inplace=1", "format=bgra", "hwupload"),
            filter = "overlay_vaapi=repeatlast=0",
        )
    }

    override fun encoderArguments(
        context: HardwareContext,
        maxBitrate: Int,
        target: VideoTarget,
    ): List<String> = encoder.arguments(maxBitrate, target) + context.lowPowerArguments()

    /** Only Intel has two encoders in a chip. */
    private fun HardwareContext.lowPowerArguments(): List<String> =
        if (isLowPower && device.maker != AMD) listOf("-low_power", "1") else emptyList()

    protected val HardwareDevice.node: String get() = checkNotNull(address)
}

/** Everything with VAAPI, for all cards that have a driver. libva chooses it. */
internal class VaapiPlatform(
    findNodes: () -> List<RenderNode> = ::findRenderNodes,
) : VaapiSurfacePlatform(findNodes) {
    override val encoder: VideoEncoder = VideoEncoder.VAAPI

    override fun openNode(path: String): List<String> = listOf("-init_hw_device", "vaapi=va:$path")

    override fun createDevice(node: RenderNode): HardwareDevice = node.toDevice("vaapi", "VAAPI")
}
