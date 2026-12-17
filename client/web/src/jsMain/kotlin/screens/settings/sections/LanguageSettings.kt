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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastLevel
import anystream.models.TrackPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The languages that are used until a user chooses other tracks for a movie or show. */
internal class LanguageSettings(
    val loaded: Loaded<TrackPreferences>,
    val failures: Int,
    val isSaving: Boolean,
    val onSave: (TrackPreferences) -> Unit,
)

@Composable
internal fun rememberLanguageSettings(): LanguageSettings {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val scope = rememberCoroutineScope()
    val loaded = rememberLoaded { client.user.getTrackPreferences() }
    var failures by remember { mutableIntStateOf(0) }
    var isSaving by remember { mutableStateOf(false) }
    return LanguageSettings(loaded, failures, isSaving) { preferences ->
        if (isSaving) return@LanguageSettings
        isSaving = true
        scope.launch {
            try {
                client.user.updateTrackPreferences(preferences)
                loaded.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                failures += 1
                toaster.show("Your languages could not be saved", ToastLevel.Error)
            } finally {
                isSaving = false
            }
        }
    }
}

/** Creates the rows again when a choice could not be saved, as the browser keeps showing it. */
@Composable
internal fun LanguageRows(
    settings: LanguageSettings,
    rows: @Composable (TrackPreferences) -> Unit,
) {
    val preferences = settings.loaded.value ?: return
    key(settings.failures) { rows(preferences) }
}
