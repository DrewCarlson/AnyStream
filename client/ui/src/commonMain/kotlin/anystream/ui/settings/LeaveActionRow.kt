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
package anystream.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.client.LeaveAction
import anystream.ui.LocalAppGraph
import anystream.ui.util.supportedLeaveActions

/** Shown only where there is a choice. */
@Composable
internal fun LeaveActionRow() {
    val actions = supportedLeaveActions()
    if (actions.isEmpty()) return
    val preferences = LocalAppGraph.current.client.playbackPreferences
    var action by remember { mutableStateOf(preferences.findLeaveAction(actions)) }
    ChoiceRow(
        label = "When leaving the app",
        description = "What happens to a playing video",
        options = actions.map { it to it.label },
        selected = action,
        isEnabled = true,
        onSelect = {
            preferences.leaveAction = it
            action = it
        },
    )
}

private val LeaveAction.label: String
    get() = when (this) {
        LeaveAction.PICTURE_IN_PICTURE -> "Continue in a small window"
        LeaveAction.SOUND -> "Continue with the sound only"
        LeaveAction.PAUSE -> "Pause"
    }
