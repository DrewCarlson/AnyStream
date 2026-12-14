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
import anystream.client.mobileQualityOptions
import anystream.ui.LocalAppGraph

/** Shown only on phones and tablets. */
@Composable
internal fun MobileQualityRow() {
    val appGraph = LocalAppGraph.current
    if (appGraph.mobileData == null) return
    val preferences = appGraph.client.playbackPreferences
    var mobileQuality by remember { mutableStateOf(preferences.mobileQuality) }
    ChoiceRow(
        label = "Maximum quality on mobile data",
        description = "Also used on hotspots and other metered networks",
        options = remember { mobileQualityOptions(mobileQuality) },
        selected = mobileQuality,
        isEnabled = true,
        onSelect = {
            preferences.mobileQuality = it
            mobileQuality = it
        },
    )
}
