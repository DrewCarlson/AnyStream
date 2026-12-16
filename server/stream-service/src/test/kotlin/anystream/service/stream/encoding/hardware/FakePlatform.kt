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
import anystream.models.VideoLimit
import anystream.service.stream.MediaInfo
import anystream.service.stream.encoding.EncoderDetector
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.nio.file.Path

/** Does everything on the hardware, with filters that don't exist. */
internal class FakePlatform(
    override val encoder: VideoEncoder,
    private val device: HardwareDevice = createDevice(encoder),
) : HardwarePlatform {
    override val decodedCodecs = setOf("h264", "hevc")

    override suspend fun findDevices(ffmpeg: FFmpegRunner) = listOf(device)

    override fun deviceArguments(
        context: HardwareContext,
        steps: Set<HardwareStep>,
    ) = listOf("-device", context.device.id)

    override fun decoderArguments(
        context: HardwareContext,
        codec: String,
        keepsSurfaces: Boolean,
    ) = listOf("-decoder", if (keepsSurfaces) "surfaces" else "copied")

    override fun deinterlaceFilters(context: HardwareContext) = listOf("deinterlace_hw")

    override fun scaleFilters(
        context: HardwareContext,
        from: FrameSize,
        to: FrameSize,
        bitDepth: Int,
    ) = HardwareFilters(listOf("scale_hw=${from.width}x${from.height}:${to.width}x${to.height}:$bitDepth"), bitDepth)

    override fun toneMapFilters(
        context: HardwareContext,
        range: DynamicRange,
    ) = listOf("tonemap_hw")

    override fun overlay(context: HardwareContext) = HardwareOverlay(listOf("format=bgra", "hwupload"), "overlay_hw")
}

internal fun createDevice(
    encoder: VideoEncoder,
    card: String = encoder.name,
) = HardwareDevice(id = "$encoder-id", name = "$encoder card", card = card, driver = "1.0")

internal val ALL_STEPS = HardwareStep.entries.toSet()

internal fun createDetected(
    encoder: VideoEncoder,
    steps: Set<HardwareStep> = ALL_STEPS,
    card: String = encoder.name,
    pixelRates: Map<VideoTarget, Double> = emptyMap(),
) = DetectedDevice(
    device = createDevice(encoder, card),
    encoder = encoder,
    steps = steps,
    decoders = setOf(DecoderFormat("h264"), DecoderFormat("hevc"), DecoderFormat("hevc", bitDepth = 10)),
    toneMappedRanges = setOf(DynamicRange.HDR10),
    pixelRates = pixelRates,
    isComplete = true,
)

internal fun fakeDetector(vararg devices: DetectedDevice): EncoderDetector =
    mockk {
        coEvery { findDevices() } returns devices.toList()
        coEvery { detectCapabilities() } returns Unit
        every { detectedDevices } returns devices.toList()
        every { findPlatform(any()) } answers { FakePlatform(firstArg()) }
        every { build } returns FFmpegBuild("8.0")
        every { isHardwareEnabled } returns true
        every { isDetecting } returns false
    }

internal fun createJob(
    codec: String = "h264",
    width: Int = 1920,
    height: Int = 1080,
    bitDepth: Int = 8,
    range: DynamicRange = DynamicRange.SDR,
    isInterlaced: Boolean = false,
    rotation: Int = 0,
    target: VideoTarget = VideoTarget.H264,
    limit: VideoLimit? = null,
    subtitle: ImageSubtitle? = null,
    file: Path = Path.of("film.mkv"),
    directory: Path = Path.of("."),
) = VideoJob(
    file = file,
    video = MediaInfo.VideoTrack(
        index = 0,
        codec = codec,
        width = width,
        height = height,
        hasBFrames = false,
        bitDepth = bitDepth,
        dynamicRange = range,
        isInterlaced = isInterlaced,
        rotation = rotation,
    ),
    target = target,
    limit = limit,
    subtitle = subtitle,
    maxBitrate = 4_000_000,
    directory = directory,
)
