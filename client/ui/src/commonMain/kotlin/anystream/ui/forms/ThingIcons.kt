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
package anystream.ui.forms

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Cancel
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Email
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.NetworkCheck
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PersonOff
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.RemoveModerator
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Webhook
import androidx.compose.ui.graphics.vector.ImageVector

/** Of a thing or an action, by the name of the icon on the web. Null for one that isn't known here. */
internal fun thingIcon(name: String?): ImageVector? =
    when (name) {
        "activity" -> Icons.Rounded.NetworkCheck
        "archive" -> Icons.Rounded.Inventory2
        "arrow-counterclockwise" -> Icons.Rounded.Restore
        "arrow-repeat" -> Icons.Rounded.Refresh
        "box-arrow-right" -> Icons.AutoMirrored.Rounded.Logout
        "audiobook" -> Icons.Rounded.Headphones
        "book" -> Icons.AutoMirrored.Rounded.MenuBook
        "broadcast", "webhook" -> Icons.Rounded.Webhook
        "cast" -> Icons.Rounded.Cast
        "collection" -> Icons.Rounded.VideoLibrary
        "cloud-download", "cloud-arrow-down" -> Icons.Rounded.CloudDownload
        "download" -> Icons.Rounded.SaveAlt
        "envelope" -> Icons.Rounded.Email
        "file-earmark-text", "file-text" -> Icons.Rounded.Description
        "folder" -> Icons.Rounded.Folder
        "key" -> Icons.Rounded.Key
        "laptop" -> Icons.Rounded.Devices
        "link-45deg" -> Icons.Rounded.Link
        "movie" -> Icons.Rounded.Movie
        "music" -> Icons.Rounded.MusicNote
        "person" -> Icons.Rounded.Person
        "person-slash" -> Icons.Rounded.PersonOff
        "phone" -> Icons.Rounded.Smartphone
        "plus" -> Icons.Rounded.Add
        "power" -> Icons.Rounded.PowerSettingsNew
        "puzzle" -> Icons.Rounded.Extension
        "send" -> Icons.AutoMirrored.Rounded.Send
        "shield-slash" -> Icons.Rounded.RemoveModerator
        "site" -> Icons.Rounded.Public
        "slash-circle" -> Icons.Rounded.Block
        "trash" -> Icons.Rounded.Delete
        "tv" -> Icons.Rounded.Tv
        "x-circle" -> Icons.Rounded.Cancel
        else -> null
    }
