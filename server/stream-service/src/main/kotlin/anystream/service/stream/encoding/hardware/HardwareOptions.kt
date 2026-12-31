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

import anystream.settings.HARDWARE_CODECS

/** What [HardwareOptions.decodedCodecs] can contain. */
val DECODED_CODECS = HARDWARE_CODECS.keys

enum class LowPowerMode {
    /** Where nothing else works. */
    AUTO,
    ON,
    OFF,
}

/** What administrators choose, read again for every conversion. */
data class HardwareOptions(
    val isEnabled: Boolean = true,
    val usesEfficientCodecs: Boolean = true,
    /** The id or name of the device that is used first, empty for the least busy one. */
    val preferredDevice: String = "",
    val decodedCodecs: Set<String> = DECODED_CODECS,
    /** Whether HDR is converted to SDR by the hardware, which looks a bit different on each. */
    val mapsTones: Boolean = true,
    val lowPower: LowPowerMode = LowPowerMode.AUTO,
    /** On each graphics card at the same time, 0 for no limit. */
    val maxConversions: Int = 0,
)
