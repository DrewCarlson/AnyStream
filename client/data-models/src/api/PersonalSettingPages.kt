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

/**
 * What everybody has, with the same names and order for the server and for clients that couldn't ask one yet. It only has
 * screens that clients draw themselves. The settings of the server come between [YOUR_SETTINGS] and [MORE_SETTINGS].
 */
val YOUR_SETTINGS = SettingSection(
    id = "you",
    title = "You",
    pages = listOf(
        page(
            "account",
            "Account",
            help = "Password, devices, API keys",
            words = listOf("sign in", "connected"),
            screen("account.sign-in", "Sign-in"),
            screen("account.devices", "Devices"),
            screen("account.connections", "Connected accounts"),
            screen("account.api-keys", "API keys"),
            screen("account.privacy", "Privacy"),
            screen("account.blocked", "Blocked users"),
        ),
        page(
            "profiles",
            "Profiles",
            help = "Kids, PINs, viewing time",
            words = listOf("age limit", "kids", "household"),
            screen("profiles", null),
            screen("device.start", null, SettingScope.DEVICE),
        ),
        page(
            "home",
            "Home screen",
            help = "Rows and their order",
            words = listOf("rows", "order"),
            screen("home.rows", "Rows"),
        ),
        page(
            "playback",
            "Playback",
            help = "Quality, languages, music",
            words = emptyList(),
            screen("device.playback.video", "Video", SettingScope.DEVICE),
            screen("device.playback.watching", "While watching", SettingScope.DEVICE),
            screen("account.playback", "Audio and movies"),
            screen("account.music", "Music"),
        ),
        page(
            "subtitles",
            "Subtitles",
            help = "Language and style",
            words = listOf("captions"),
            screen("account.subtitles", "Language"),
            screen("device.subtitles", "Style", SettingScope.DEVICE),
        ),
        page(
            "device-downloads",
            "Saved on this device",
            help = "Quality, mobile data",
            words = listOf("downloads", "offline"),
            screen("device.downloads", null, SettingScope.DEVICE),
            screen("device.keep-episodes", "Keep episodes", SettingScope.DEVICE),
            icon = "saved",
        ),
    ),
)

val MORE_SETTINGS = SettingSection(
    id = "end",
    title = "More",
    pages = listOf(
        page(
            "help",
            "Help and about",
            help = null,
            words = listOf("version", "licenses", "problem"),
            screen("help", null),
        ),
    ),
)

private fun page(
    id: String,
    title: String,
    help: String?,
    words: List<String>,
    vararg groups: SettingGroup,
    icon: String = id,
) = SettingPage(id, title, help, icon, words, groups.toList())

/** The id is also the name of the screen. */
private fun screen(
    id: String,
    title: String?,
    scope: SettingScope = SettingScope.ACCOUNT,
) = SettingGroup(id = id, title = title, scope = scope, screen = id)
