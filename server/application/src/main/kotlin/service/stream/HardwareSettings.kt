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
package anystream.service.stream

import anystream.db.SettingsDao
import anystream.service.stream.encoding.hardware.DECODED_CODECS
import anystream.service.stream.encoding.hardware.HardwareOptions
import anystream.service.stream.encoding.hardware.LowPowerMode

internal suspend fun SettingsDao.readHardwareOptions(): HardwareOptions {
    val decoded = getText("hardware.decoded_codecs").trim('"').lowercase()
    return HardwareOptions(
        isEnabled = getBoolean("hardware.enabled", default = true),
        preferredDevice = getText("hardware.preferred_device"),
        decodedCodecs = if (decoded == "all") DECODED_CODECS else decoded.split(',').map(String::trim).toSet(),
        mapsTones = getBoolean("hardware.tone_mapping", default = true),
        lowPower = LowPowerMode.entries.find { it.name.equals(getText("hardware.low_power"), ignoreCase = true) } ?: LowPowerMode.AUTO,
        maxConversions = getInt("hardware.max_conversions", default = 0),
    )
}
