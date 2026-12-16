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
import anystream.service.stream.encoding.VideoEncoder
import anystream.service.stream.encoding.VideoTarget
import kotlinx.serialization.Serializable

/** What was found out about a device with tests. */
@Serializable
internal data class DetectedDevice(
    val device: HardwareDevice,
    /** Identifies the [HardwarePlatform]. */
    val encoder: VideoEncoder,
    /** All that work with at least some videos. Without [HardwareStep.ENCODE] nothing else is used. */
    val steps: Set<HardwareStep> = emptySet(),
    val decoders: Set<DecoderFormat> = emptySet(),
    /** What can be converted to SDR. */
    val toneMappedRanges: Set<DynamicRange> = emptySet(),
    /** How many pixels it encodes in a second, for the targets other than H.264 that work. */
    val pixelRates: Map<VideoTarget, Double> = emptyMap(),
    /** Whether it only encodes in the low power mode. */
    val needsLowPower: Boolean = false,
    /** What ffmpeg reported for everything that doesn't work, by what was tried. */
    val problems: Map<String, String> = emptyMap(),
    /** False while only encoding to H.264 was tested. */
    val isComplete: Boolean = false,
) {
    val isWorking: Boolean get() = HardwareStep.ENCODE in steps

    fun supports(target: VideoTarget): Boolean = isWorking && (target == VideoTarget.H264 || target in pixelRates)
}
