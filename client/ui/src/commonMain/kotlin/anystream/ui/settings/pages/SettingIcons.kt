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
package anystream.ui.settings.pages

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.Backup
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Webhook
import androidx.compose.ui.graphics.vector.ImageVector
import anystream.presentation.settings.pages.SettingResult
import anystream.presentation.settings.things.ThingKind

/** Of a page by the name that the server gives it. Later servers can have others. */
internal fun pageIcon(name: String?): ImageVector =
    when (name) {
        "account" -> Icons.Rounded.Person
        "profiles" -> Icons.Rounded.SwitchAccount
        "home" -> Icons.Rounded.Home
        "playback" -> Icons.Rounded.PlayCircle
        "subtitles" -> Icons.Rounded.Subtitles
        "saved" -> Icons.Rounded.Download
        "help" -> Icons.AutoMirrored.Rounded.HelpOutline
        "overview" -> Icons.Rounded.Dns
        "statistics" -> Icons.Rounded.BarChart
        "libraries" -> Icons.Rounded.VideoLibrary
        "metadata" -> Icons.Rounded.Description
        "downloads" -> Icons.Rounded.CloudDownload
        "transcoding" -> Icons.Rounded.Memory
        "network" -> Icons.Rounded.Lan
        "users" -> Icons.Rounded.Group
        "integrations" -> Icons.Rounded.Extension
        "backups" -> Icons.Rounded.Backup
        else -> Icons.Rounded.Tune
    }

private val ThingKind.image: ImageVector
    get() = when (this) {
        ThingKind.LIBRARY -> Icons.Rounded.VideoLibrary
        ThingKind.USER -> Icons.Rounded.Person
        ThingKind.PROFILE -> Icons.Rounded.SwitchAccount
        ThingKind.API_KEY -> Icons.Rounded.Key
        ThingKind.DEVICE -> Icons.Rounded.Devices
        ThingKind.BLOCKED -> Icons.Rounded.Person
        ThingKind.WEBHOOK -> Icons.Rounded.Webhook
        ThingKind.PLUGIN -> Icons.Rounded.Extension
        ThingKind.DOWNLOAD_CLIENT -> Icons.Rounded.CloudDownload
        ThingKind.SEARCH_SITE -> Icons.Rounded.TravelExplore
        ThingKind.QUALITY -> Icons.Rounded.HighQuality
        ThingKind.FILE_NAMES -> Icons.Rounded.Description
        ThingKind.BACKUP -> Icons.Rounded.Backup
    }

/** Tells what kind of thing it is. */
internal val SettingResult.image: ImageVector get() = entry?.thing?.image ?: pageIcon(icon)
