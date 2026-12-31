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
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import kotlinx.serialization.Serializable

/** All that are tried, best first. Each one is described in docs/development/hardware-conversion.md. */
internal val HARDWARE_PLATFORMS: List<HardwarePlatform> = listOf(
    NvidiaPlatform(),
    createQuickSyncPlatform(),
    // Cards of NVIDIA use NVENC, their driver can't encode with VAAPI.
    AmdVaapiPlatform(others = VaapiPlatform { findRenderNodes().filter { it.maker != AMD && it.maker != NVIDIA } }),
    AmfPlatform(),
    VideoToolboxPlatform(),
    RockchipPlatform(),
    V4l2Platform(),
    VulkanPlatform(),
)

/** A graphics card as one [HardwarePlatform] sees it. */
@Serializable
internal data class HardwareDevice(
    /** Unique among all platforms and the same after a restart. */
    val id: String,
    /** For people. */
    val name: String,
    /** The same for all platforms that use this card, as they share its encoder. */
    val card: String,
    /** How ffmpeg finds it, like a path or a number. Null for the only one. */
    val address: String? = null,
    /** The tests are repeated when it changes, and at every start when it isn't known. */
    val driver: String? = null,
    /** False when it is only tried, as most computers don't have it. */
    val isFound: Boolean = true,
    /** The number that the PCI standard gave the maker of the card, null when it isn't known or doesn't matter. */
    val maker: String? = null,
    /** Others that reach the same card and that filters can use, when [HardwarePlatform.findDevices] looks for them. */
    val interfaces: Set<String> = emptySet(),
    /** The number that the maker gave this kind of card, as others can have the same [id] and [driver]. */
    val model: String? = null,
    val isIntegrated: Boolean? = null,
)

/** What a [HardwarePlatform] can decide with. */
internal class HardwareContext(
    val device: HardwareDevice,
    val ffmpeg: FFmpegBuild,
    val isLowPower: Boolean = false,
)

/** @param bitDepth of the pictures that leave the filters, 8 (nv12) or 10 (p010). */
internal data class HardwareFilters(
    val filters: List<String>,
    val bitDepth: Int,
)

/**
 * Draws one video on another.
 *
 * @param subtitleFilters for the pictures of the subtitle, which have the right size already and are in the memory.
 * @param filter with the video as its first and the subtitle as its second input.
 * @param videoFilters for the pictures of the video before that, when [filter] needs them in another format.
 */
internal data class HardwareOverlay(
    val subtitleFilters: List<String>,
    val filter: String,
    val videoFilters: List<String> = emptyList(),
)

/**
 * A programming interface for graphics hardware. Functions return null for what isn't possible with this ffmpeg, and
 * don't need to know whether the card can do it: everything is tested before it is used, one [HardwareStep] at a time.
 *
 * Pictures that are "on the hardware" are what all functions here take and return, unless they say otherwise. The
 * planner decides when they are moved. All filters belong to the same graph, so they can't use labels.
 */
internal interface HardwarePlatform {
    /** Unique, as it also identifies the platform. */
    val encoder: VideoEncoder

    /** The codecs that some cards can decode, by the name that ffprobe has for them. */
    val decodedCodecs: Set<String> get() = emptySet()

    /**
     * Whether decoded pictures still tell which field is the first, without which they can't be deinterlaced. Interlaced
     * video is decoded by the processor otherwise.
     */
    val keepsFieldOrder: Boolean get() = true

    /** Filters whose options differ between versions, for [FFmpegBuild.hasOption]. */
    val inspectedFilters: Set<String> get() = emptySet()

    /** Whether some devices only encode in the way that [HardwareContext.isLowPower] asks for. */
    val hasLowPowerMode: Boolean get() = false

    /** Reaches the same cards as other platforms, so it is only used when none of those works. */
    val isGeneric: Boolean get() = false

    /** Called at every start, so it has to be quick. */
    suspend fun findDevices(ffmpeg: FFmpegRunner): List<HardwareDevice>

    /** Opens the device, before all inputs. [steps] are those that it is used for. */
    fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ): List<String>

    /**
     * Decodes the input that follows.
     *
     * @param keepsSurfaces whether pictures stay on the hardware. They are copied to the memory otherwise, where the
     * decoder should be one that ffmpeg replaces by software when it doesn't support a file.
     */
    fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ): List<String>? = null

    /** Moves pictures from the memory to the hardware. */
    fun uploadFilters(
        context: HardwareContext,
        bitDepth: Int,
    ): List<String> = listOf("format=${surfaceFormat(bitDepth)}", "hwupload")

    /** The other way. The format of what is downloaded can't be converted at the same time. */
    fun downloadFilters(
        context: HardwareContext,
        bitDepth: Int,
    ): List<String> = listOf("hwdownload", "format=${surfaceFormat(bitDepth)}")

    /** Keeps the number of frames, not one for each field. */
    fun deinterlaceFilters(context: HardwareContext): List<String>? = null

    /** False when [scaleFilters] only changes the size. The encoder has to accept pictures with 10 bits for all targets then. */
    fun convertsBitDepth(context: HardwareContext): Boolean = true

    /** Also called with the same size when only the [bitDepth] has to change, which it should have afterwards. */
    fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ): HardwareFilters? = null

    /** From 10 bits with this [range] to BT.709 with 8 bits. White at 203 nits should reach about 85% of the signal. */
    fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ): List<String>? = null

    /** For video with 8 bits. */
    fun overlay(context: HardwareContext): HardwareOverlay? = null

    /** Moves pictures from the memory to the encoder, with a device that was opened for any of the steps. */
    fun encoderUploadFilters(
        context: HardwareContext,
        target: VideoTarget,
    ): List<String> = listOf(encoder.inputFilter(target))

    /** Moves pictures to the encoder when that is on another kind of device than the filters. */
    fun encoderFilters(
        context: HardwareContext,
        target: VideoTarget,
    ): List<String> = emptyList()

    fun encoderArguments(
        context: HardwareContext,
        maxBitrate: Int,
        target: VideoTarget,
    ): List<String> = encoder.arguments(maxBitrate, target)

    /** How busy the card is from 0 to 1, null when that isn't known. */
    suspend fun readLoad(device: HardwareDevice): Float? = null
}

/** How pictures with this many bits are stored on all kinds of hardware. */
internal fun surfaceFormat(bitDepth: Int): String = if (bitDepth > 8) "p010le" else "nv12"

/** What [HardwarePlatform.decodedCodecs] is tested with. */
@Serializable
internal data class DecoderFormat(
    val codec: String,
    val bitDepth: Int = 8,
    val isInterlaced: Boolean = false,
) {
    override fun toString(): String =
        listOfNotNull(codec, "10 bit".takeIf { bitDepth > 8 }, "interlaced".takeIf { isInterlaced }).joinToString(" ")
}

internal val MediaInfo.VideoTrack.surfaceBitDepth: Int get() = if ((bitDepth ?: 8) > 8) 10 else 8

/** Null when no hardware has a format for it. */
internal val MediaInfo.VideoTrack.decoderFormat: DecoderFormat?
    get() {
        val isSupported = (bitDepth ?: 8) <= 10 && pixelFormat?.let { "420" in it || it == "nv12" || it == "p010le" } != false
        return if (isSupported) DecoderFormat(codec, surfaceBitDepth, isInterlaced) else null
    }
