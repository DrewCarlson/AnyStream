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
package anystream.presentation.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.api.MusicApiClient
import anystream.models.MusicPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO

data class MusicSettings(
    /** What the server has stored, so a choice that can't be saved is never shown. */
    val preferences: MusicPreferences,
    val isSaving: Boolean,
    val hasFailedToSave: Boolean,
    val onPreferencesChanged: (MusicPreferences) -> Unit,
)

/** Null until they are loaded, and always for older servers and users without a library. */
@Composable
fun rememberMusicSettings(music: MusicApiClient): MusicSettings? {
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<MusicPreferences?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var hasFailedToSave by remember { mutableStateOf(false) }

    LaunchedEffect(music) {
        try {
            saved = music.getPreferences()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The other settings can still be changed.
        }
    }
    return MusicSettings(
        preferences = saved ?: return null,
        isSaving = isSaving,
        hasFailedToSave = hasFailedToSave,
        onPreferencesChanged = { changed ->
            if (!isSaving && changed != saved) {
                isSaving = true
                hasFailedToSave = false
                scope.launch {
                    try {
                        // Leaving the screen right after a choice must not discard it.
                        saved = withContext(NonCancellable) { music.updatePreferences(changed) }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        hasFailedToSave = true
                    } finally {
                        isSaving = false
                    }
                }
            }
        },
    )
}

val Duration.crossfadeLabel: String get() = if (this == ZERO) "Off" else "$inWholeSeconds seconds"
