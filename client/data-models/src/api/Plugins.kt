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
package anystream.models.api

import anystream.models.TolerantEnumSerializer
import anystream.models.TolerantEnumSetSerializer
import dev.drewhamilton.poko.Poko
import kotlinx.serialization.Serializable
import kotlin.time.Instant

/** What a plugin adds to the server. */
enum class PluginFeature {
    METADATA,
    SUBTITLES,
    NOTIFICATIONS,
    TASKS,
}

/** How a setting of a plugin is entered, its value is always a text. */
enum class PluginSettingType {
    TEXT,

    /** Never sent to clients. */
    SECRET,

    /** A whole number. */
    NUMBER,

    /** Either `true` or `false`. */
    SWITCH,

    /** One of [PluginSettingInfo.choices]. */
    CHOICE,
}

internal object PluginFeaturesSerializer : TolerantEnumSetSerializer<PluginFeature>(PluginFeature.entries)

internal object PluginSettingTypeSerializer : TolerantEnumSerializer<PluginSettingType>(PluginSettingType.entries)

@Poko
@Serializable
class PluginsResponse(
    /** Where the server looks for plugins. */
    val folder: String,
    val plugins: List<PluginInfo> = emptyList(),
    /** Why the folder can't be read. */
    val problem: String? = null,
)

@Poko
@Serializable
class PluginInfo(
    /** Null when the file isn't a plugin that can be read. */
    val id: String?,
    /** Null when the file of an enabled plugin is gone. */
    val fileName: String?,
    val name: String,
    val version: String? = null,
    val author: String? = null,
    val description: String = "",
    /** Whether an administrator wants to use it. */
    val isEnabled: Boolean = false,
    /** Whether it could be enabled, otherwise there is a [problem]. */
    val isUsable: Boolean = true,
    /** Neither running nor a [problem] means that an enabled plugin is starting. */
    val isRunning: Boolean = false,
    /** Only known while it is running. */
    @Serializable(PluginFeaturesSerializer::class)
    val features: Set<PluginFeature> = emptySet(),
    /** Why it can't be used or didn't start. */
    val problem: String? = null,
    /** The last thing that went wrong while it is running. */
    val lastFailure: PluginFailure? = null,
    val settings: List<PluginSettingInfo> = emptyList(),
)

@Poko
@Serializable
class PluginFailure(
    val time: Instant,
    val message: String,
)

@Poko
@Serializable
class PluginSettingInfo(
    val key: String,
    val title: String,
    val description: String = "",
    /** Null for types that only newer servers know. */
    @Serializable(PluginSettingTypeSerializer::class)
    val type: PluginSettingType? = PluginSettingType.TEXT,
    val choices: List<String> = emptyList(),
    val isRequired: Boolean = false,
    /** The default when nobody has changed it. Empty for a secret. */
    val value: String = "",
    /** Also true for a secret. */
    val hasValue: Boolean = false,
)

/** Turns a plugin on or off, or changes its settings. */
@Poko
@Serializable
class PluginBody(
    val isEnabled: Boolean,
    /** Those that change by their key. An empty value restores the default. */
    val settings: Map<String, String> = emptyMap(),
)
