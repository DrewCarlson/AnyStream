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
package anystream.models.api

import anystream.models.HardwareStep
import anystream.models.HardwareStepsSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** The graphics hardware that converts videos. */
@Poko
@Serializable
class HardwareStatus(
    /** False when only the processor may convert videos. */
    val isEnabled: Boolean,
    /** While it is found out what the devices can do, until then they do less. */
    val isDetecting: Boolean,
    /** Null when ffmpeg can't be started, or isn't asked because the hardware is turned off. */
    val ffmpegVersion: String?,
    /** Best first. A graphics card is listed once for each of the programming interfaces that can use it. */
    val devices: List<HardwareDeviceStatus>,
    /** What went wrong lately, newest first. */
    val failures: List<HardwareFailure>,
    /** Null on servers that only report capabilities. */
    val efficientCodecsEnabled: Boolean? = null,
    val enabledDecoders: Set<String>? = null,
)

@Poko
@Serializable
class HardwareDeviceStatus(
    /** Stays the same when the server starts again, for the setting that prefers one. */
    val id: String,
    val name: String,
    val driver: String?,
    /** False when it isn't used, [problems] tells why. */
    val isWorking: Boolean,
    /** The names that ffmpeg has for them. */
    val encoders: List<String>,
    /** For example "hevc 10 bit". */
    val decoders: List<String>,
    @Serializable(HardwareStepsSerializer::class)
    val steps: Set<HardwareStep>,
    /** What ffmpeg reported for everything that doesn't work, by what was tried. */
    val problems: Map<String, String>,
    /** The conversions on the graphics card. */
    val running: Int,
    /** How many it may have at the same time, null when nothing limits them. */
    val maxConversions: Int?,
    /** How busy it is with everything on this computer from 0 to 1, null when that isn't known. */
    val load: Float?,
    /** What can be done when it doesn't work, null when only [problems] can tell. */
    val hint: String? = null,
    /** True for a media engine built into the processor, false for a separate card, null when unknown. */
    val isIntegrated: Boolean? = null,
)

@Poko
@Serializable
class HardwareFailure(
    val time: Instant,
    val deviceId: String,
    val fileName: String,
    /** All that the device did for this video. */
    @Serializable(HardwareStepsSerializer::class)
    val steps: Set<HardwareStep>,
    /** What it doesn't do for this file for a while. Empty when it only had too many conversions. */
    @Serializable(HardwareStepsSerializer::class)
    val avoidedSteps: Set<HardwareStep>,
    /** From ffmpeg. */
    val reason: String,
)
