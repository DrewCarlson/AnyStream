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
package anystream.components.settings

/** By the names that the server, the pages of the settings and the things in them use. */
private val ICONS = mapOf(
    "account" to "person",
    "profiles" to "people",
    "home" to "house",
    "playback" to "play-circle",
    "subtitles" to "badge-cc",
    "device-downloads" to "download",
    "overview" to "speedometer2",
    "statistics" to "bar-chart",
    "libraries" to "collection",
    "metadata" to "card-text",
    "downloads" to "cloud-download",
    "transcoding" to "lightning-charge",
    "network" to "globe",
    "users" to "person-gear",
    "integrations" to "puzzle",
    "backups" to "archive",
    "help" to "question-circle",
    "activity" to "activity",
    "files" to "file-earmark-text",
    "storage" to "device-hdd",
    "optimized" to "stars",
    "problems" to "flag",
    "health" to "heart-pulse",
    "library" to "collection",
    "user" to "person",
    "person" to "person",
    "profile" to "person",
    "invite" to "envelope",
    "envelope" to "envelope",
    "device" to "laptop",
    "phone" to "phone",
    "tablet" to "tablet",
    "tv" to "tv",
    "computer" to "laptop",
    "browser" to "globe",
    "api-key" to "key",
    "key" to "key",
    "webhook" to "broadcast",
    "plugin" to "puzzle",
    "client" to "cloud-download",
    "download" to "cloud-download",
    "site" to "globe2",
    "quality" to "badge-hd",
    "names" to "file-earmark-text",
    "file" to "file-earmark-text",
    "backup" to "archive",
    "folder" to "folder",
    "movie" to "film",
    "music" to "music-note-beamed",
    "audiobook" to "headphones",
    "book" to "book",
    "podcast" to "mic",
)

/** The class of the icon with this [name], a neutral one for names that only newer servers have. */
internal fun settingIcon(name: String?): String = "bi-" + (ICONS[name] ?: name?.takeIf { it in ICONS.values } ?: "gear")

private val ACTION_ICONS = mapOf(
    "add" to "plus-lg",
    "plus" to "plus-lg",
    "delete" to "trash",
    "test" to "send",
)

/** Of a [anystream.presentation.settings.things.ThingAction], most of which have the name of the icon itself. */
internal fun actionIcon(name: String): String = "bi-" + (ACTION_ICONS[name] ?: name)
