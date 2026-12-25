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
package anystream.ui.profile

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import anystream.presentation.newepisodes.toBadge
import anystream.presentation.profile.ProfileScreenModel
import anystream.ui.components.Avatar
import anystream.ui.components.isQrScannerSupported
import anystream.ui.settings.ActionRow
import anystream.ui.settings.NavigationRow
import anystream.ui.settings.SettingsGroup
import anystream.ui.theme.Space
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.arrowKeys
import anystream.ui.util.listWidth
import anystream.ui.util.takesFocus

@Composable
fun ProfileScreen(
    model: ProfileScreenModel,
    modifier: Modifier = Modifier,
) {
    var isSigningOut by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .listWidth()
            .padding(bottom = Space.l),
    ) {
        SettingsGroup(title = null) {
            UserHeader(model)
            NavigationRow("Switch profile", model.onSwitchProfileClicked, icon = Icons.Rounded.SwitchAccount, isFirst = true)
        }
        SettingsGroup("Your library") {
            if (model.newEpisodesCount != null) {
                NavigationRow(
                    label = "New episodes",
                    onClick = model.onNewEpisodesClicked,
                    icon = Icons.Rounded.Notifications,
                    badge = model.newEpisodesCount.toBadge(),
                )
            }
            NavigationRow("Playlists", model.onPlaylistsClicked, icon = Icons.AutoMirrored.Rounded.PlaylistPlay)
            NavigationRow("History", model.onHistoryClicked, icon = Icons.Rounded.History)
            model.onDownloadsClicked?.let { onClick ->
                NavigationRow(
                    label = "Downloads",
                    onClick = onClick,
                    icon = Icons.Rounded.Download,
                    value = model.downloadCount.takeIf { it > 0 }?.toString(),
                )
            }
        }
        SettingsGroup("You") {
            NavigationRow("Account", model.onAccountClicked, icon = Icons.Rounded.Person)
            NavigationRow("Home screen", model.onHomeSettingsClicked, icon = Icons.Rounded.Home)
            NavigationRow("Playback", model.onPlaybackSettingsClicked, icon = Icons.Rounded.PlayCircle)
            NavigationRow("Subtitles", model.onSubtitleSettingsClicked, icon = Icons.Rounded.Subtitles)
        }
        SettingsGroup(title = null) {
            if (isQrScannerSupported() && !LocalKeyFocus.current.isTelevision) {
                NavigationRow("Pair a device", model.onPairDeviceClicked, icon = Icons.Rounded.QrCodeScanner)
            }
            NavigationRow("Problem reports", model.onProblemReportsClicked, icon = Icons.Rounded.Flag)
            model.onServerClicked?.let { NavigationRow("Server", it, icon = Icons.Rounded.Dns) }
            ActionRow(
                label = if (model.isLoggingOut) "Signing out…" else "Sign out",
                onClick = { if (model.downloadCount > 0 && !model.isLoggingOut) isSigningOut = true else model.onLogoutClicked() },
                icon = Icons.AutoMirrored.Rounded.Logout,
            )
        }
    }
    if (isSigningOut) {
        AlertDialog(
            onDismissRequest = { isSigningOut = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Sign out?") },
            text = { Text("Your downloads are deleted from this device.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isSigningOut = false
                        model.onLogoutClicked()
                    },
                ) { Text("Sign out") }
            },
            dismissButton = {
                TextButton(onClick = { isSigningOut = false }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}

@Composable
private fun UserHeader(model: ProfileScreenModel) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(Space.m),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.m),
    ) {
        Avatar(model.user, size = 56.dp)
        Column {
            Text(
                text = model.user?.displayName.orEmpty(),
                style = MaterialTheme.typography.headlineSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            val username = model.user?.takeUnless { it.isManaged || it.username == it.displayName }?.username
            listOfNotNull(username, model.serverUrl).forEach { detail ->
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
