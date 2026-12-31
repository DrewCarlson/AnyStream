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
import anystream.service.stream.encoding.hardware.HardwareOptions
import anystream.service.stream.encoding.hardware.LowPowerMode
import anystream.settings.ServerSettings
import anystream.settings.Setting

internal suspend fun SettingsDao.readHardwareOptions(): HardwareOptions {
    val values = readGroup("hardware")

    fun <T : Any> get(setting: Setting<T>): T = values[setting.key]?.let(setting::read) ?: setting.default

    val lowPower = get(ServerSettings.LowPowerEncoding)
    return HardwareOptions(
        isEnabled = get(ServerSettings.UseHardware),
        usesEfficientCodecs = get(ServerSettings.EfficientCodecs),
        preferredDevice = get(ServerSettings.PreferredCard),
        decodedCodecs = get(ServerSettings.HardwareDecoding),
        mapsTones = get(ServerSettings.HardwareToneMapping),
        lowPower = LowPowerMode.entries.find { it.name.equals(lowPower, ignoreCase = true) } ?: LowPowerMode.AUTO,
        maxConversions = get(ServerSettings.TranscodesPerCard),
    )
}
