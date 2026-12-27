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
package anystream.client

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val ADVANCED_KEY = "SHOW_ADVANCED_SETTINGS"

/** How the user looks at the settings on this device. */
class SettingsPreferences(
    private val dataStore: SessionDataStore,
) {
    private val shown = MutableStateFlow(dataStore.read(ADVANCED_KEY) == "true")

    /** Whether the rarely needed settings are unfolded, on all pages alike. */
    val isAdvancedShown: StateFlow<Boolean> = shown.asStateFlow()

    fun showAdvanced(isShown: Boolean) {
        shown.value = isShown
        dataStore.write(ADVANCED_KEY, "$isShown")
    }
}
