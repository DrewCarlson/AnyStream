/*
 * AnyStream
 * Copyright (C) 2021 AnyStream Maintainers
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
package anystream.ui.together

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.Devices
import androidx.compose.material.icons.filled.Group
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import anystream.client.AnyStreamClient
import anystream.client.together.TogetherClient
import anystream.client.together.label
import anystream.client.together.status
import anystream.models.MediaLinkId
import anystream.models.api.DeviceId
import anystream.models.api.OtherSession
import anystream.models.api.PlayerCommand
import anystream.models.api.RemoteDevice
import anystream.models.api.WatchGroup
import anystream.ui.components.BottomSheet
import anystream.ui.components.SecondaryLabelColor
import anystream.ui.util.rememberLinkSharing
import anystream.ui.util.takesFocus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.time.Duration

/**
 * What the user looks at, to play it on another device or with others.
 *
 * @param position null to continue where the user has stopped.
 * @param onMoved after another device has taken it over.
 */
internal class PlayOffer(
    val mediaLinkId: MediaLinkId,
    val position: () -> Duration? = { null },
    val onMoved: () -> Unit = {},
)

/** The other devices of the user, and who watches together with them. */
@Composable
internal fun TogetherSheet(
    client: AnyStreamClient,
    offer: PlayOffer?,
    onDismiss: () -> Unit,
) {
    val together = client.together
    val group by together.group.collectAsState()
    val devices by together.devices.collectAsState()
    var controlledId by remember { mutableStateOf<DeviceId?>(null) }
    val controlled = devices.devices.find { it.id == controlledId }
    BottomSheet(onDismiss) {
        if (controlled?.player != null) {
            SheetRow("All devices", Icons.AutoMirrored.Filled.ArrowBack, onClick = { controlledId = null })
            RemoteControl(controlled, devices.receivedAt, onCommand = { together.control(controlled.id, it) })
            return@BottomSheet
        }
        val currentGroup = group
        if (currentGroup != null) {
            CurrentGroup(together, currentGroup, onDismiss)
        } else if (offer != null) {
            StartGroup(together, offer, onDismiss)
        }
        DeviceList(
            client = client,
            devices = devices,
            offer = offer,
            isFirst = group == null && offer == null,
            onControl = { controlledId = it.id },
            onDismiss = onDismiss,
        )
    }
}

@Composable
private fun StartGroup(
    together: TogetherClient,
    offer: PlayOffer,
    onDismiss: () -> Unit,
) {
    Column {
        SheetTitle("Watch together")
        SheetRow(
            label = "Start a group",
            icon = Icons.Default.Group,
            detail = "Everybody sees the same moment. Invite others afterwards",
            onClick = {
                together.createGroup(offer.mediaLinkId, offer.position())
                onDismiss()
            },
            modifier = Modifier.takesFocus(),
        )
    }
}

@Composable
private fun CurrentGroup(
    together: TogetherClient,
    group: WatchGroup,
    onDismiss: () -> Unit,
) {
    Column {
        SheetTitle("Watching together")
        group.members.forEach { member -> SheetRow(member.label, Icons.Default.Person, detail = member.status) }
        LaunchedEffect(group.members.size) { together.findUsers() }
        val users by together.onlineUsers.collectAsState()
        var invited by remember { mutableStateOf(emptySet<String>()) }
        users.orEmpty().forEach { user ->
            SheetRow(
                label = "Invite ${user.name}",
                icon = Icons.Default.PersonAdd,
                detail = if (user.id.value in invited) "Invited" else null,
                onClick = {
                    together.invite(user.id)
                    invited = invited + user.id.value
                },
            )
        }
        if (users?.isEmpty() == true) SheetText("Nobody else is online who can see this.")
        val sharing = rememberLinkSharing()
        val url = together.groupUrl(group)
        if (sharing != null && url != null) {
            var message by remember { mutableStateOf<String?>(null) }
            SheetRow(
                label = "Share an invitation",
                icon = Icons.Default.Share,
                detail = message,
                onClick = {
                    message = try {
                        sharing.share("Watch ${group.title} together", url)
                        sharing.confirmation
                    } catch (_: Exception) {
                        "Couldn't share the link"
                    }
                },
            )
        }
        SheetRow(
            label = "Leave the group",
            icon = Icons.AutoMirrored.Filled.Logout,
            detail = "The others go on without you",
            onClick = {
                together.leaveGroup()
                onDismiss()
            },
            modifier = Modifier.takesFocus(),
        )
    }
}

@Composable
private fun DeviceList(
    client: AnyStreamClient,
    devices: TogetherClient.Devices,
    offer: PlayOffer?,
    isFirst: Boolean,
    onControl: (RemoteDevice) -> Unit,
    onDismiss: () -> Unit,
) {
    SheetTitle("Your devices")
    if (devices.devices.isEmpty() && devices.sessions.isEmpty()) {
        SheetText("Open AnyStream on another device to control it from here.")
    }
    devices.devices.forEachIndexed { index, device ->
        val focus = Modifier.takesFocus(isFirst && index == 0)
        if (device.player != null) {
            SheetRow(
                label = "Control ${device.name}",
                icon = Icons.Default.Devices,
                detail = device.status,
                onClick = { onControl(device) },
                modifier = focus,
            )
        }
        if (offer != null) {
            SheetRow(
                label = "Play on ${device.name}",
                icon = Icons.Default.PlayArrow,
                detail = device.client,
                onClick = {
                    if (client.together.control(device.id, PlayerCommand.Open(offer.mediaLinkId, offer.position()))) offer.onMoved()
                    onDismiss()
                },
            )
        } else if (device.player == null) {
            SheetRow(device.name, Icons.Default.Devices, detail = device.status)
        }
    }
    devices.sessions.forEach { session -> StopSession(client, session) }
}

/** For players that can't do more, like older apps. */
@Composable
private fun StopSession(
    client: AnyStreamClient,
    session: OtherSession,
) {
    val scope = rememberCoroutineScope()
    var hasFailed by remember(session.id) { mutableStateOf(false) }
    SheetRow(
        label = "Stop ${listOfNotNull(session.title, session.subtitle).joinToString(" · ")}",
        icon = Icons.Default.Stop,
        detail = if (hasFailed) "It couldn't be stopped" else "Plays on another device",
        onClick = {
            scope.launch {
                hasFailed = try {
                    !client.stream.stopStreamSession(session.id)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    true
                }
            }
        },
    )
}

@Composable
internal fun SheetTitle(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.titleMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).semantics { heading() },
    )
}

@Composable
private fun SheetText(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        color = SecondaryLabelColor,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
    )
}

/** @param onClick null for something that is only read. */
@Composable
private fun SheetRow(
    label: String,
    icon: ImageVector,
    modifier: Modifier = Modifier,
    detail: String? = null,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier.semantics(true) {})
            .heightIn(min = 52.dp)
            .padding(horizontal = 24.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = SecondaryLabelColor)
        Column {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (detail != null) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = SecondaryLabelColor,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
