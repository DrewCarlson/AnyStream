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
import anystream.service.stream.createDeinterlaceFilters
import anystream.service.stream.createScaleFilters
import anystream.service.stream.encoding.FrameSize
import anystream.service.stream.encoding.ImageSubtitle
import anystream.service.stream.encoding.ToneMapper
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import anystream.service.stream.encoding.encodedSize
import anystream.service.stream.encoding.overlaySize
import java.nio.file.Path

/** What the server reports about an ffmpeg that does nothing anymore. ffmpeg has a message of its own that begins like this. */
internal const val STALLED_PROBLEM = "Nothing was written for"

/** The same before the first segment. */
internal const val STALLED_START_PROBLEM = "Nothing was written at the start for"

/** What ffmpeg reports when the hardware can't decode a file, or when a filter gets the pictures of the software instead. */
private val DECODER_PROBLEMS = listOf(
    "Failed setup for format",
    "hardware accelerator failed to decode",
    "No decoder surfaces left",
    "Error while opening decoder",
    "Impossible to convert between the formats",
)

/** Those that depend most on the driver first. Several can use the same filter. */
private val FRAGILE_STEPS = listOf(HardwareStep.TONE_MAP, HardwareStep.OVERLAY, HardwareStep.DEINTERLACE, HardwareStep.SCALE)

/** Used by several steps, so they don't tell which one failed. */
private val COMMON_FILTERS = setOf("format", "hwmap", "hwupload", "hwdownload", "setparams", "sidedata")

/** A video that has to be encoded. */
internal data class VideoJob(
    val file: Path,
    val video: MediaInfo.VideoTrack,
    val target: VideoTarget,
    /** What the video has to fit into. */
    val limit: VideoLimit?,
    val subtitle: ImageSubtitle?,
    /** In bits per second. */
    val maxBitrate: Int,
    /** For files that filters need. */
    val directory: Path,
)

/** A device with the part of its abilities that may be used for a video. */
internal class UsableDevice(
    val detected: DetectedDevice,
    val platform: HardwarePlatform,
    val context: HardwareContext,
    val steps: Set<HardwareStep>,
)

/** The arguments of ffmpeg that convert a video. */
internal class VideoPipeline(
    val encoder: VideoEncoder,
    /** What the hardware does. */
    val steps: Set<HardwareStep>,
    /** Before the input with the video. */
    val inputArguments: List<String>,
    /** Everything before a subtitle is drawn. */
    val videoFilters: List<String>,
    /** Moves the pictures to the encoder, empty when they are there already. */
    val encoderFilters: List<String>,
    /** Null when subtitles are drawn by the processor. */
    val overlay: HardwareOverlay?,
    val encoderArguments: List<String>,
    /** The names of the filters that each step uses on the hardware. */
    private val filterNames: Map<HardwareStep, Set<String>>,
) {
    /**
     * The [steps] that should be avoided after ffmpeg failed with [message]. Never empty, so that there is an end to
     * trying others.
     */
    fun findSuspects(message: String): Set<HardwareStep> {
        // Players wait too long when several steps are tried until ffmpeg stalls.
        if (STALLED_PROBLEM in message) return steps
        // Usually the decoder. Without it, only the software is left after another try.
        if (STALLED_START_PROBLEM in message) return if (HardwareStep.DECODE in steps) setOf(HardwareStep.DECODE) else steps
        if (HardwareStep.DECODE in steps && DECODER_PROBLEMS.any { it in message }) return setOf(HardwareStep.DECODE)
        FRAGILE_STEPS.firstOrNull { step -> filterNames[step].orEmpty().any { it in message } }?.let { return setOf(it) }
        val (moving, others) = (steps - HardwareStep.ENCODE).partition { it == HardwareStep.DECODE || it == HardwareStep.SCALE }
        return others.ifEmpty { moving }.ifEmpty { listOf(HardwareStep.ENCODE) }.toSet()
    }
}

/** @param software creates the filters, which can write a file. */
private class PipelineStep(
    val step: HardwareStep,
    val hardware: HardwareFilters?,
    val software: () -> List<String>,
)

/** Null for [device] means that everything is done by the processor. */
internal fun planPipeline(
    job: VideoJob,
    device: UsableDevice? = null,
): VideoPipeline {
    val video = job.video
    val encoder = device?.platform?.encoder ?: VideoEncoder.SOFTWARE
    val mapsTones = video.dynamicRange != job.target.dynamicRange && video.dynamicRange != DynamicRange.SDR
    val toneMap = device?.takeIf { mapsTones }?.toneMapFilters(video.dynamicRange)
    // The other hardware would convert its colors wrong, as they are stored as IPT.
    val isUnusual = video.dynamicRange == DynamicRange.DOLBY_VISION && toneMap == null
    val usable = device?.takeIf { !isUnusual }
    val overlay = usable?.createOverlay(job)
    val steps = createSteps(job, usable, mapsTones, toneMap, overlay)

    // Hardware filters need the pictures there, and ffmpeg only rotates them in the memory.
    val canKeepSurfaces = video.rotation % 360 == 0 && (steps.isEmpty() || steps.first().hardware != null)
    val surfaceDecoder = if (canKeepSurfaces) usable?.findDecoder(video, keepsSurfaces = true) else null
    val decoderArguments = surfaceDecoder ?: usable?.findDecoder(video, keepsSurfaces = false)

    val usedSteps = mutableSetOf<HardwareStep>()
    if (decoderArguments != null) usedSteps += HardwareStep.DECODE
    val filters = mutableListOf<String>()
    var isOnHardware = surfaceDecoder != null
    var bitDepth = video.surfaceBitDepth
    steps.forEachIndexed { index, step ->
        // Pictures are only moved back to the hardware when they can stay there.
        if (step.hardware != null && usable != null && (isOnHardware || steps.drop(index).all { it.hardware != null })) {
            if (!isOnHardware) filters += usable.platform.uploadFilters(usable.context, bitDepth)
            isOnHardware = true
            filters += step.hardware.filters
            bitDepth = step.hardware.bitDepth
            usedSteps += step.step
        } else {
            if (isOnHardware && usable != null) filters += usable.platform.downloadFilters(usable.context, bitDepth)
            isOnHardware = false
            filters += step.software()
            if (step.step == HardwareStep.TONE_MAP) bitDepth = 8
        }
    }
    if (device != null) usedSteps += HardwareStep.ENCODE
    val colorFilter = when {
        job.target == VideoTarget.HEVC_HDR10 -> ToneMapper.KEEP_HDR10
        HardwareStep.TONE_MAP in usedSteps -> ToneMapper.createHardwareFilter(video.dynamicRange)
        else -> ToneMapper.createInputFilter(video.dynamicRange)
    }
    return VideoPipeline(
        encoder = encoder,
        steps = usedSteps,
        inputArguments = device?.run { platform.deviceArguments(context, usedSteps) }.orEmpty() + decoderArguments.orEmpty(),
        videoFilters = listOfNotNull(colorFilter) + filters,
        encoderFilters = if (isOnHardware && usable != null) {
            usable.platform.encoderFilters(usable.context, job.target)
        } else {
            device?.run { platform.encoderUploadFilters(context, job.target) } ?: listOf(encoder.inputFilter(job.target))
        },
        overlay = overlay?.takeIf { HardwareStep.OVERLAY in usedSteps },
        encoderArguments = device?.run { platform.encoderArguments(context, job.maxBitrate, job.target) }
            ?: encoder.arguments(job.maxBitrate, job.target),
        filterNames = steps
            .filter { it.step in usedSteps }
            .associate {
                it.step to it.hardware
                    ?.filters
                    .orEmpty()
                    .filterNames()
            }.plus(HardwareStep.OVERLAY to overlay?.run { videoFilters + filter }.orEmpty().filterNames()),
    )
}

/** What has to be done between decoding and encoding. */
private fun createSteps(
    job: VideoJob,
    device: UsableDevice?,
    mapsTones: Boolean,
    toneMap: List<String>?,
    overlay: HardwareOverlay?,
): List<PipelineStep> {
    val video = job.video
    val keepsBitDepth = mapsTones || device?.run { !platform.convertsBitDepth(context) } == true
    val bitDepth = if (keepsBitDepth) video.surfaceBitDepth else job.target.bitDepth
    val scaleFilters = createScaleFilters(video, job.limit)
    return listOfNotNull(
        PipelineStep(
            step = HardwareStep.DEINTERLACE,
            hardware = device
                ?.takeIf { HardwareStep.DEINTERLACE in it.steps }
                ?.run { platform.deinterlaceFilters(context) }
                ?.let { HardwareFilters(it, video.surfaceBitDepth) },
            software = { createDeinterlaceFilters(video) },
        ).takeIf { video.isInterlaced },
        PipelineStep(
            step = HardwareStep.SCALE,
            hardware = device?.takeIf { HardwareStep.SCALE in it.steps }?.scaleFilters(video, job.limit, bitDepth),
            software = { scaleFilters },
        ).takeIf { scaleFilters.isNotEmpty() || (device != null && bitDepth != video.surfaceBitDepth) },
        PipelineStep(
            step = HardwareStep.TONE_MAP,
            hardware = toneMap?.let { HardwareFilters(it + ToneMapper.REMOVE_HDR_METADATA, bitDepth = 8) },
            software = { ToneMapper.createFilters(video.dynamicRange, job.directory) },
        ).takeIf { mapsTones },
        PipelineStep(
            step = HardwareStep.OVERLAY,
            // The filter itself needs two inputs, so it isn't part of the list.
            hardware = overlay?.let { HardwareFilters(it.videoFilters, bitDepth = 8) },
            software = { emptyList() },
        ).takeIf { job.subtitle != null },
    )
}

/** Null when [video] has to be decoded by the processor. */
internal fun UsableDevice.findDecoder(
    video: MediaInfo.VideoTrack,
    keepsSurfaces: Boolean,
): List<String>? {
    val format = video.decoderFormat ?: return null
    if (HardwareStep.DECODE !in steps || format !in detected.decoders) return null
    return platform.decoderArguments(context, format.codec, keepsSurfaces)
}

private fun UsableDevice.toneMapFilters(range: DynamicRange): List<String>? =
    if (HardwareStep.TONE_MAP in steps && range in detected.toneMappedRanges) platform.toneMapFilters(context, range) else null

private fun UsableDevice.scaleFilters(
    video: MediaInfo.VideoTrack,
    limit: VideoLimit?,
    bitDepth: Int,
): HardwareFilters? {
    val from = FrameSize(video.width ?: return null, video.height ?: return null)
    // Pictures in the memory were rotated already.
    val stored = if (video.rotation % 180 == 0) from else FrameSize(from.height, from.width)
    return platform.scaleFilters(context, stored, video.encodedSize(limit), bitDepth)
}

/** Null when black bars have to be added for the subtitle, too. */
private fun UsableDevice.createOverlay(job: VideoJob): HardwareOverlay? {
    val subtitle = job.subtitle ?: return null
    val needsBars = job.video.overlaySize(subtitle, job.limit) != job.video.encodedSize(job.limit)
    return if (HardwareStep.OVERLAY in steps && !needsBars && job.target.bitDepth == 8) platform.overlay(context) else null
}

/** Input options and filters for a job that reads individual frames into system memory. */
internal data class FramePipeline(
    val inputArguments: List<String>,
    val filters: List<String> = emptyList(),
    val scaled: Boolean = false,
    val toneMapped: Boolean = false,
)

internal fun UsableDevice.planFrames(
    video: MediaInfo.VideoTrack,
    size: FrameSize?,
    mapsTones: Boolean,
): FramePipeline? {
    val range = video.dynamicRange
    val canKeepFrames = video.rotation % 360 == 0
    val toneMap = if (canKeepFrames && mapsTones && range != DynamicRange.SDR) toneMapFilters(range) else null
    // Preserve Dolby Vision color information when the hardware can't convert it.
    if (range == DynamicRange.DOLBY_VISION && toneMap == null) return null
    val scale = if (canKeepFrames && HardwareStep.SCALE in steps && size != null && video.width != null && video.height != null) {
        platform.scaleFilters(context, FrameSize(video.width, video.height), size, video.surfaceBitDepth)
    } else {
        null
    }
    val keepsFrames = scale != null || toneMap != null
    val decoder = findDecoder(video, keepsSurfaces = keepsFrames) ?: return null
    val used = mutableSetOf(HardwareStep.DECODE)
    val filters = buildList {
        if (scale != null) {
            used += HardwareStep.SCALE
            addAll(scale.filters)
        }
        if (toneMap != null) {
            used += HardwareStep.TONE_MAP
            addAll(toneMap)
            addAll(ToneMapper.REMOVE_HDR_METADATA)
        }
        if (keepsFrames) {
            val depth = if (toneMap != null) 8 else scale?.bitDepth ?: video.surfaceBitDepth
            addAll(platform.downloadFilters(context, depth))
        }
    }
    return FramePipeline(platform.deviceArguments(context, used) + decoder, filters, scale != null, toneMap != null)
}

private fun List<String>.filterNames(): Set<String> = flatMap { it.split(',') }.map { it.substringBefore('=') }.toSet() - COMMON_FILTERS
