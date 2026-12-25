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
package anystream.ui.video

import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.cast.CAST_LABEL
import anystream.ui.components.BottomSheet
import anystream.ui.components.SheetTitle
import anystream.ui.together.SheetRow
import anystream.ui.together.SheetText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

data class CastTarget(
    val id: String,
    val name: String,
)

data class CastStatus(
    /** Of the device that plays or will play, null for none. */
    val deviceName: String? = null,
    val isConnected: Boolean = false,
    /** Whether the last attempt to connect has failed. */
    val hasFailed: Boolean = false,
)

/** TVs in the network that play instead of this device. */
interface CastDevices {
    /** Searches as long as it is collected. */
    val targets: Flow<List<CastTarget>>
    val status: StateFlow<CastStatus>

    fun connect(target: CastTarget)

    /** Playback continues on this device. */
    fun disconnect()
}

/** Closes with the screen of the player, which is another one once a TV is connected or disconnected. */
@Composable
internal fun CastSheet(
    targets: List<CastTarget>,
    status: CastStatus,
    onConnect: (CastTarget) -> Unit,
    onDisconnect: () -> Unit,
    onDismiss: () -> Unit,
) {
    var hasTried by remember { mutableStateOf(false) }
    BottomSheet(onDismiss) {
        Column {
            SheetTitle(CAST_LABEL)
            if (status.isConnected) {
                SheetRow(
                    label = "Continue on this device",
                    icon = Icons.Rounded.Smartphone,
                    detail = status.deviceName?.let { "Playing on $it" },
                    onClick = onDisconnect,
                )
            } else {
                targets.forEach { target ->
                    SheetRow(
                        label = target.name,
                        icon = Icons.Rounded.Tv,
                        detail = if (target.name == status.deviceName) "Connecting" else null,
                        onClick = {
                            hasTried = true
                            onConnect(target)
                        },
                    )
                }
                if (targets.isEmpty()) SheetText("No TVs found on your network")
                if (hasTried && status.hasFailed) SheetText("Couldn't connect to the TV. Try again.")
            }
        }
    }
}
