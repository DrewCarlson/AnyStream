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
package anystream.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import anystream.presentation.music.ListensRemoval
import anystream.ui.theme.Corners
import anystream.ui.util.arrowKeys
import anystream.ui.util.focusShape
import anystream.ui.util.keepsFocus
import anystream.ui.util.takesFocus

@Composable
internal fun ListensRemovalRow(removal: ListensRemoval) {
    var isAsking by rememberSaveable { mutableStateOf(false) }
    SettingsRow(
        label = "Clear listening history",
        description = removal.status,
        isEnabled = true,
        modifier = Modifier
            .keepsFocus()
            .focusShape(Corners.medium)
            .clickable(role = Role.Button) { isAsking = true }
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {}
    if (isAsking) {
        AlertDialog(
            onDismissRequest = { isAsking = false },
            modifier = Modifier.arrowKeys(),
            title = { Text("Clear listening history?") },
            text = { Text("This resets your recently played and most played music and can't be undone.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        isAsking = false
                        removal.onRemove()
                    },
                ) { Text("Clear") }
            },
            dismissButton = {
                TextButton(onClick = { isAsking = false }, modifier = Modifier.takesFocus()) { Text("Cancel") }
            },
        )
    }
}
