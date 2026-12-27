/*
 * AnyStream
 * Copyright (C) 2026 AnyStream Maintainers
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
package anystream.service.settings

import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingOption
import anystream.models.api.formatSettingHours
import anystream.models.api.parseSettingHours
import anystream.settings.ServerSettings
import anystream.settings.Setting

/** What users see as one setting, which is stored in one or more rows of the table. */
internal interface SettingRow {
    val field: SettingField
    val settings: List<Setting<*>>

    /** @param stored has all [settings]. Null when a value can't be read. */
    fun show(stored: Map<Setting<*>, String>): List<String>?

    /** The opposite for [values] that were checked. Settings without a value stay as they are. */
    fun store(values: List<String>): Map<Setting<*>, String>

    fun storeDefault(): Map<Setting<*>, String> = settings.associateWith { it.storedDefault }
}

internal fun rowOf(setting: Setting<*>): SettingRow =
    object : SettingRow {
        override val field = setting.field
        override val settings = listOf(setting)

        override fun show(stored: Map<Setting<*>, String>) = setting.show(stored.getValue(setting))

        override fun store(values: List<String>) = mapOf(setting to setting.store(values))
    }

/** Off, or the username of who devices watch as. */
internal object DlnaRow : SettingRow {
    override val field = SettingField(
        id = "dlna",
        type = SettingFieldType.CHOICE,
        title = "DLNA server",
        help = "TVs and other DLNA devices play without signing in. They see what the chosen user can see, with the same limits.",
        default = "",
        named = listOf(SettingOption("", "Off")),
        words = listOf("tv", "upnp"),
    )
    override val settings = listOf(ServerSettings.DlnaEnabled, ServerSettings.DlnaUser)

    override fun show(stored: Map<Setting<*>, String>): List<String>? {
        val isEnabled = ServerSettings.DlnaEnabled.read(stored.getValue(ServerSettings.DlnaEnabled)) ?: return null
        val username = ServerSettings.DlnaUser.read(stored.getValue(ServerSettings.DlnaUser)) ?: return null
        // Older apps save it as it was typed, but usernames are in lower case.
        return listOf(if (isEnabled) username.lowercase() else "")
    }

    override fun store(values: List<String>): Map<Setting<*>, String> {
        val username = values.single()
        if (username.isEmpty()) return mapOf(ServerSettings.DlnaEnabled to ServerSettings.DlnaEnabled.store(listOf("false")))
        return mapOf(
            ServerSettings.DlnaEnabled to ServerSettings.DlnaEnabled.store(listOf("true")),
            ServerSettings.DlnaUser to ServerSettings.DlnaUser.store(listOf(username)),
        )
    }
}

/** The hours in the time zone of the server. */
internal object OptimizingHoursRow : SettingRow {
    override val field = SettingField(
        id = "prepared.hours",
        type = SettingFieldType.TIME_RANGE,
        title = "Create optimized versions",
        help = "In the time zone of the server.",
        default = "",
        named = listOf(SettingOption("", "All day")),
        words = listOf("schedule", "start", "stop", "optimizing"),
    )
    override val settings = listOf(ServerSettings.OptimizeFromHour, ServerSettings.OptimizeUntilHour)

    override fun show(stored: Map<Setting<*>, String>): List<String>? {
        val (start, end) = settings.map { setting ->
            setting
                .show(stored.getValue(setting))
                ?.single()
                ?.toInt()
                ?.takeIf { it in 0..23 } ?: return null
        }
        return listOf(if (start == end) "" else formatSettingHours(start, end))
    }

    override fun store(values: List<String>): Map<Setting<*>, String> {
        val (start, end) = parseSettingHours(values.single()) ?: (0 to 0)
        return mapOf(
            ServerSettings.OptimizeFromHour to "$start",
            ServerSettings.OptimizeUntilHour to "$end",
        )
    }
}
