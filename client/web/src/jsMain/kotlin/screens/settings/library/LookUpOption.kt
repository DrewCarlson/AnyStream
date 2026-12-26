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
package anystream.screens.settings.library

import androidx.compose.runtime.*
import anystream.LocalAnyStreamClient
import anystream.client.AnyStreamClient
import anystream.models.MediaKind
import anystream.models.Permission
import anystream.screens.settings.SettingsToggleRow

private const val LOOK_UP_MUSIC = "music.look_up_details"
private const val LOOK_UP_BOOKS = "books.look_up_details"
private const val USE_SERVICE_FOR_BOOKS = "books.use_metadata_service"

/** Whether missing details of a library are looked up online. Books and audiobooks have the same setting. */
@Stable
internal class LookUpDetails(
    private val client: AnyStreamClient,
    private val kind: MediaKind,
) {
    /** Null until it is loaded, it can't be changed then. */
    var isOn by mutableStateOf<Boolean?>(null)
        private set

    /** Whoever turned this on earlier may have chosen to only ask Open Library. */
    private var onlyAsksOpenLibrary by mutableStateOf(false)

    val description: String
        get() = when {
            kind == MediaKind.MUSIC -> {
                "Gets missing covers, genres, and years from AnyStream's metadata service, " +
                    "which receives the names of your albums and their artists."
            }

            onlyAsksOpenLibrary -> {
                "Gets missing descriptions, covers, and genres of all books and audiobooks from Open Library, " +
                    "which receives their titles, authors, and ISBNs."
            }

            else -> {
                "Gets missing descriptions, covers, and genres of all books and audiobooks. AnyStream's metadata service " +
                    "and Open Library receive their titles, authors, and ISBNs."
            }
        }

    suspend fun load() {
        val isSet = isSet(if (kind == MediaKind.MUSIC) LOOK_UP_MUSIC else LOOK_UP_BOOKS)
        if (kind != MediaKind.MUSIC) onlyAsksOpenLibrary = isSet == true && isSet(USE_SERVICE_FOR_BOOKS) == false
        isOn = isSet
    }

    suspend fun save(isOn: Boolean) {
        if (isOn == this.isOn) return
        if (kind == MediaKind.MUSIC) {
            client.settings.update(LOOK_UP_MUSIC, isOn.toString())
        } else {
            if (isOn) client.settings.update(USE_SERVICE_FOR_BOOKS, "true")
            client.settings.update(LOOK_UP_BOOKS, isOn.toString())
            onlyAsksOpenLibrary = false
        }
        this.isOn = isOn
    }

    private suspend fun isSet(key: String): Boolean? = runCatching { client.settings.get(key).value == "true" }.getOrNull()
}

/** Null when nothing is looked up for this [kind], or the user can't change it. */
@Composable
internal fun rememberLookUpDetails(kind: MediaKind): LookUpDetails? {
    val client = LocalAnyStreamClient.current
    val permissions by remember { client.user.permissions }.collectAsState(client.user.userPermissions())
    val isAvailable = kind == MediaKind.MUSIC || kind == MediaKind.BOOK || kind == MediaKind.AUDIOBOOK
    if (!isAvailable || !Permission.check(Permission.ConfigureSystem, permissions.orEmpty())) return null
    val details = remember(kind) { LookUpDetails(client, kind) }
    LaunchedEffect(details) { details.load() }
    return details
}

@Composable
internal fun LookUpOption(
    details: LookUpDetails,
    isOn: Boolean,
    isEnabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    SettingsToggleRow(
        label = "Look up details online",
        description = details.description,
        checked = isOn,
        isEnabled = isEnabled && details.isOn != null,
        onCheckedChange = onChange,
    )
}
