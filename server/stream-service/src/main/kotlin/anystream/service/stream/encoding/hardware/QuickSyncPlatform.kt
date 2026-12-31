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
import anystream.service.stream.IS_WINDOWS
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget

/** More than any computer has. */
private const val MAX_ADAPTERS = 8
private val ADAPTER = Regex("""Using device ([0-9a-f]{4}):([0-9a-f]{4}) \((.+)\)\.""")
private val KERNEL = Regex("""^(\d+)\.(\d+)(?:\.(\d+))?""")

/** Quick Sync uses the devices and pictures of the system, which are different ones on Linux and Windows. */
internal fun createQuickSyncPlatform(): HardwarePlatform = if (IS_WINDOWS) QuickSyncWindowsPlatform() else QuickSyncLinuxPlatform()

/** Encodes with Quick Sync after everything else was done with VAAPI. */
internal class QuickSyncLinuxPlatform(
    findNodes: () -> List<RenderNode> = ::findRenderNodes,
    kernel: String = System.getProperty("os.version"),
) : VaapiSurfacePlatform(findNodes) {
    override val encoder: VideoEncoder = VideoEncoder.QUICK_SYNC

    private val canHang = hangsWithOpenCl(kernel)

    /** Quick Sync needs this driver, older chips have another one that only works with [VaapiPlatform]. */
    override fun openNode(path: String): List<String> = listOf("-init_hw_device", "vaapi=va:$path,driver=iHD")

    override fun createDevice(node: RenderNode): HardwareDevice? =
        if (node.maker == INTEL || node.maker == null) {
            node.toDevice("qsv", "Quick Sync").copy(isFound = node.maker != null)
        } else {
            null
        }

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> {
        val encoder = if (HardwareStep.ENCODE in steps) listOf("-init_hw_device", "qsv=qs@va") else emptyList()
        return super.deviceArguments(context, steps) + encoder
    }

    override fun encoderFilters(
        context: HardwareContext,
        target: VideoTarget,
    ): List<String> = listOf("hwmap=derive_device=qsv", "format=qsv")

    override fun encoderArguments(
        context: HardwareContext,
        maxBitrate: Int,
        target: VideoTarget,
    ): List<String> =
        super.encoderArguments(context, maxBitrate, target) +
            if (canHang && OPENCL in context.device.interfaces) listOf("-async_depth", "1") else emptyList()
}

/**
 * The driver i915 of Linux 5.18 to 6.1.3 can hang when tone mapping with OpenCL and Quick Sync run at the same time, see
 * https://github.com/intel/media-driver/issues/1456. It was fixed in 6.0.18, too.
 */
private fun hangsWithOpenCl(kernel: String): Boolean {
    val numbers = KERNEL.find(kernel)?.groupValues?.drop(1) ?: return false
    val version = numbers.fold(0) { sum, number -> sum * 1000 + (number.toIntOrNull() ?: 0) }
    return version in 5_018_000..6_001_003 && version !in 6_000_018..6_000_999
}

/**
 * Everything with Quick Sync on a device of Direct3D 11. The devices are called `qs` and `dx`.
 *
 * Intel counts the pictures of a video in advance, so there have to be enough of them for uploads.
 */
internal class QuickSyncWindowsPlatform : HardwarePlatform {
    override val encoder: VideoEncoder = VideoEncoder.QUICK_SYNC

    override val decodedCodecs: Set<String> = DECODED_CODECS

    override val inspectedFilters: Set<String> = setOf(OPENCL_TONE_MAP, "vpp_qsv")

    override val hasLowPowerMode: Boolean = true

    override suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice> {
        val devices = mutableListOf<HardwareDevice>()
        for (index in 0 until MAX_ADAPTERS) {
            // For a number without a card, ffmpeg opens the default one and doesn't report a name.
            val adapter = ADAPTER.find(ffmpeg.open(openAdapter("$index"), logLevel = "info").output) ?: break
            val (maker, model, name) = adapter.destructured
            if ("0x$maker" != INTEL) continue
            // The numbers change with the connected screens.
            val same = devices.count { it.id.startsWith("qsv-$model") }
            val id = if (same == 0) "qsv-$model" else "qsv-$model-${same + 1}"
            val hasOpenCl = ffmpeg.open(openQuickSync("$index") + listOf("-init_hw_device", "opencl=ocl@qs")).problem == null
            devices += HardwareDevice(
                id = id,
                name = "$name (Quick Sync)",
                card = id,
                address = "$index",
                maker = INTEL,
                isIntegrated = when {
                    "UHD Graphics" in name || "HD Graphics" in name || "Iris" in name -> true
                    "Arc(TM) A" in name || "Arc(TM) B" in name -> false
                    else -> null
                },
                interfaces = if (hasOpenCl) setOf(OPENCL) else emptySet(),
            )
        }
        return devices
    }

    private fun openAdapter(index: String): List<String> = listOf("-init_hw_device", "d3d11va=dx:$index")

    private fun openQuickSync(index: String): List<String> = openAdapter(index) + listOf("-init_hw_device", "qsv=qs@dx")

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String> = openQuickSync(checkNotNull(context.device.address)) + listOf("-filter_hw_device", "qs")

    /** The decoders of Quick Sync are never replaced by software, those of Direct3D are. */
    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String> =
        if (keepsSurfaces) {
            listOf("-hwaccel", "qsv", "-hwaccel_device", "qs", "-hwaccel_output_format", "qsv")
        } else {
            listOf("-hwaccel", "d3d11va", "-hwaccel_device", "dx")
        }

    override fun uploadFilters(
        context: HardwareContext,
        bitDepth: Int,
    ): List<String> = listOf("format=${surfaceFormat(bitDepth)}", UPLOAD)

    override fun deinterlaceFilters(context: HardwareContext): List<String>? =
        // The filter deinterlace_qsv would return two pictures for each frame.
        listOf("vpp_qsv=deinterlace=advanced:rate=frame").takeIf { context.ffmpeg.hasOption("vpp_qsv", "rate") }

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? {
        if (!context.ffmpeg.hasFilter("vpp_qsv")) return null
        return HardwareFilters(listOf("vpp_qsv=w=${to.width}:h=${to.height}:format=${surfaceFormat(bitDepth)}"), bitDepth)
    }

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        // The decoder of Quick Sync doesn't pass on the metadata of Dolby Vision, and converts it wrong without an error.
        if (range == DynamicRange.DOLBY_VISION) return null
        return context.mapToOpenCl(range, surfaces = "qsv") ?: createIntelToneMap(context, range)
    }

    /**
     * With the video processor of the chip, which only knows HDR10. The original filter does nothing when a file doesn't
     * tell how bright it is. Only the one of Jellyfin, which has the other option, assumes something then.
     */
    private fun createIntelToneMap(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? {
        val hasFilter = listOf("tonemap", "passthrough").all { context.ffmpeg.hasOption("vpp_qsv", it) }
        if (!hasFilter || range != DynamicRange.HDR10) return null
        // Jellyfin makes the video brighter by the same amount, as the result is too dark.
        return listOf("vpp_qsv=procamp=1:brightness=16:async_depth=2", "vpp_qsv=tonemap=1:format=nv12:async_depth=2")
    }

    /** The original filter loses pictures while there is no subtitle. Jellyfin corrects it in the patch that adds the option. */
    override fun overlay(context: HardwareContext): HardwareOverlay? {
        if (!context.ffmpeg.hasFilter("overlay_qsv") || !context.ffmpeg.hasOption("vpp_qsv", "passthrough")) return null
        return HardwareOverlay(listOf("format=bgra", UPLOAD), "overlay_qsv=repeatlast=0")
    }

    override fun encoderArguments(
        context: HardwareContext,
        maxBitrate: Int,
        target: VideoTarget,
    ): List<String> = encoder.arguments(maxBitrate, target) + if (context.isLowPower) listOf("-low_power", "1") else emptyList()

    private companion object {
        /** As many pictures as Jellyfin has, some chips fail with fewer. */
        const val UPLOAD = "hwupload=extra_hw_frames=64"
    }
}
