/*
 * AnyStream
 * Copyright (C) 2025 AnyStream Maintainers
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

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import anystream.presentation.profile.ProfileScreenModel
import anystream.ui.components.isQrScannerSupported
import anystream.ui.generated.resources.*
import anystream.ui.util.LocalKeyFocus
import anystream.ui.util.keepsFocus
import org.jetbrains.compose.resources.DrawableResource
import org.jetbrains.compose.resources.painterResource

@Composable
fun ProfileScreen(
    model: ProfileScreenModel,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState()),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 10.dp)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Spacer(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
            )

            Column {
                Text(
                    text = model.user?.displayName.orEmpty(),
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                listOfNotNull(model.user?.username, model.serverUrl).forEach { detail ->
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        ProfileOption(
            label = "Account",
            icon = Res.drawable.ic_curved_password,
            onClick = model.onAccountClicked,
            isFirst = true,
        )
        ProfileOption(
            label = "History",
            icon = Res.drawable.ic_curved_activity,
            onClick = model.onHistoryClicked,
        )
        ProfileOption(
            label = "Playlists",
            icon = Res.drawable.ic_menu,
            onClick = model.onPlaylistsClicked,
        )
        ProfileOption(
            label = "Playback",
            icon = Res.drawable.ic_curved_settings,
            onClick = model.onPlaybackSettingsClicked,
        )
        if (isQrScannerSupported() && !LocalKeyFocus.current.isTelevision) {
            ProfileOption(
                label = "Pair Device",
                icon = Res.drawable.ic_curved_scan,
                onClick = model.onPairDeviceClicked,
            )
        }
        ProfileOption(
            label = "Logout",
            icon = Res.drawable.ic_curved_logout,
            onClick = model.onLogoutClicked,
        )
    }
}

@Composable
private fun ProfileOption(
    label: String,
    icon: DrawableResource,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isFirst: Boolean = false,
) {
    Row(
        modifier = modifier
            .keepsFocus(isFirst)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = 24.dp)
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Box(
            modifier = Modifier.size(28.dp),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painterResource(icon),
                contentDescription = null,
                modifier = Modifier.fillMaxHeight(),
                colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurface),
                alignment = Alignment.Center,
            )
        }

        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.SemiBold,
        )
    }
}
