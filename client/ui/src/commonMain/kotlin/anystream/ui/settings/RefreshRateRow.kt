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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import anystream.ui.LocalAppGraph
import anystream.ui.util.supportedRefreshRateModes

/** Shown only where the display can switch. */
@Composable
internal fun RefreshRateRow() {
    val modes = supportedRefreshRateModes()
    if (modes.isEmpty()) return
    val preferences = LocalAppGraph.current.client.playbackPreferences
    var mode by remember { mutableStateOf(preferences.refreshRateMode) }
    ChoiceRow(
        label = "Match the refresh rate",
        description = "Movies move evenly when the display uses their frame rate. The system can have a setting that limits it.",
        options = modes.map { it to it.label },
        // Without another choice nothing happens.
        selected = mode.takeIf(modes::contains) ?: modes.last(),
        isEnabled = true,
        onSelect = {
            preferences.refreshRateMode = it
            mode = it
        },
    )
}
