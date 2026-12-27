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
package anystream.presentation.settings.pages

import anystream.models.api.MORE_SETTINGS
import anystream.models.api.SettingCondition
import anystream.models.api.SettingField
import anystream.models.api.SettingFieldType
import anystream.models.api.SettingGroup
import anystream.models.api.SettingOption
import anystream.models.api.SettingPage
import anystream.models.api.SettingPages
import anystream.models.api.SettingScope
import anystream.models.api.SettingSection
import anystream.models.api.SettingValue
import anystream.models.api.YOUR_SETTINGS

internal const val DAY = 86_400

internal val delay = SettingField(
    id = "watcher.debounce_ms",
    type = SettingFieldType.NUMBER,
    title = "Delay before reading changed files",
    help = "Gives files time to finish copying.",
    default = "2",
    min = "0",
    max = "60",
    unit = "SECONDS",
    words = listOf("debounce"),
)
internal val interval = SettingField(
    id = "libraries.scan_interval",
    type = SettingFieldType.DURATION,
    title = "Scan interval",
    default = "$DAY",
    min = "3600",
    max = "${30 * DAY}",
    units = listOf("HOURS", "DAYS"),
    isInterval = true,
    named = listOf(SettingOption("0", "Off")),
    presets = listOf("43200", "$DAY", "${7 * DAY}"),
    words = listOf("schedule"),
)
internal val storage = SettingField(
    id = "downloads.max_gb",
    type = SettingFieldType.NUMBER,
    title = "Storage",
    default = "0",
    min = "1",
    max = "1000000",
    unit = "GB",
    named = listOf(SettingOption("0", "No limit")),
    presets = listOf("25", "2000"),
)
internal val retryDelays = SettingField(
    id = "jobs.retry_backoff",
    type = SettingFieldType.LIST,
    title = "Retry delays",
    defaults = listOf("30", "120"),
    min = "1",
    max = "$DAY",
    units = listOf("SECONDS", "MINUTES", "HOURS"),
    itemType = SettingFieldType.DURATION,
)
internal val networks = SettingField(
    id = "streaming.local_networks",
    type = SettingFieldType.LIST,
    title = "Home network",
    defaults = listOf("::1"),
    named = listOf(SettingOption("", "None")),
    itemType = SettingFieldType.TEXT,
    example = "192.168.1.0/24",
)
internal val hardware = SettingField("hardware.enabled", SettingFieldType.SWITCH, "Use hardware acceleration", default = "true")
internal val card = SettingField(
    id = "hardware.preferred_device",
    type = SettingFieldType.CHOICE,
    title = "Preferred graphics card",
    default = "",
    named = listOf(SettingOption("", "Least busy")),
)
internal val codecs = SettingField(
    id = "hardware.decoded_codecs",
    type = SettingFieldType.CHOICES,
    title = "Hardware decoding",
    defaults = listOf("h264", "hevc"),
    named = listOf(SettingOption("", "Off"), SettingOption("*", "All codecs")),
    options = listOf(SettingOption("h264", "H.264"), SettingOption("hevc", "HEVC")),
)
internal val key = SettingField("scrobbling.trakt_id", SettingFieldType.SECRET, "Client ID", words = listOf("scrobbling"))
internal val user = SettingField(
    id = "subtitles.user",
    type = SettingFieldType.TEXT,
    title = "Username",
    default = "",
    named = listOf(SettingOption("", "Not set")),
)

internal val address = SettingField("music.address", SettingFieldType.TEXT, "Address", default = "")

/** Only a newer version knows its type. */
internal val color = SettingField("theme.color", null, "Color")
internal val quality = SettingField(
    id = "d.quality",
    type = SettingFieldType.CHOICE,
    title = "Maximum quality",
    default = "original",
    options = listOf(SettingOption("original", "Original"), SettingOption("8", "1080p, 8 Mbps")),
)

private val whenHardwareIsUsed = SettingCondition(hardware.id, "true")

private fun server(
    id: String,
    title: String?,
    vararg fields: SettingField,
) = SettingGroup(id, title, scope = SettingScope.SERVER, fields = fields.toList())

internal val serverSection = SettingSection(
    id = "server",
    title = "Server",
    note = "Applies to everyone",
    pages = listOf(
        SettingPage(
            id = "libraries",
            title = "Libraries",
            words = listOf("folders"),
            groups = listOf(
                SettingGroup("libraries", "Your libraries", scope = SettingScope.SERVER, screen = "libraries"),
                server("libraries.scanning", "Scanning", interval, storage),
                server("libraries.files", "Files", delay, retryDelays, networks).copy(isAdvanced = true),
            ),
        ),
        SettingPage(
            id = "transcoding",
            title = "Transcoding",
            words = listOf("gpu"),
            groups = listOf(
                server("transcoding.hardware", "Hardware acceleration", hardware, color),
                server("transcoding.advanced", "Graphics cards", card, codecs).copy(isAdvanced = true, shownIf = whenHardwareIsUsed),
            ),
        ),
        SettingPage(
            id = "integrations",
            title = "Integrations",
            groups = listOf(
                server("integrations.connections", "Connections"),
                server("integrations.trakt", "Trakt", key, user).copy(saveTogether = true, testAction = "trakt.test"),
                server("integrations.music", "Music", address).copy(saveTogether = true),
                SettingGroup("radio", "Radio", scope = SettingScope.SERVER, screen = "radio"),
            ),
        ),
    ),
)
internal val allPages = SettingPages(listOf(YOUR_SETTINGS, serverSection, MORE_SETTINGS))

internal fun valueOf(
    vararg values: String,
    version: String = "1",
) = SettingValue(value = values.singleOrNull(), text = values.joinToString(), version = version)

internal fun listOfValues(vararg values: String) = SettingValue(values = values.toList(), text = values.joinToString(), version = "1")

internal val allValues = mapOf(
    interval.id to valueOf("$DAY"),
    storage.id to valueOf("0"),
    delay.id to valueOf("2"),
    retryDelays.id to listOfValues("30", "120"),
    networks.id to listOfValues("::1"),
    hardware.id to valueOf("true"),
    color.id to valueOf("red").copy(text = "Red"),
    card.id to valueOf("").copy(text = "Least busy", options = listOf(SettingOption("gpu0", "Card A"))),
    codecs.id to listOfValues("h264", "hevc"),
    key.id to SettingValue(hasValue = true, text = "Saved", version = "1"),
    user.id to valueOf(""),
    address.id to valueOf(""),
)

private val personalScreens = (YOUR_SETTINGS.pages + MORE_SETTINGS.pages).flatMap { it.groups }.mapNotNull { it.screen }

/** Like an app that has every screen but no storage for downloads. */
internal fun slotsWith(
    video: SettingSlot = SettingSlot.Screen(),
    isBrowser: Boolean = false,
    entries: List<SettingEntry> = emptyList(),
) = SettingSlots(
    screens = personalScreens.associateWith<String, SettingSlot?> { SettingSlot.Screen() } + mapOf(
        "device.downloads" to null,
        "device.keep-episodes" to null,
        "device.playback.video" to video,
        "libraries" to SettingSlot.Screen(listOf(SettingEntry("movies", "Family movies", "Scanned today", listOf("/media")))),
    ),
    isBrowser = isBrowser,
    entries = entries,
)
