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
package anystream.presentation.player

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.api.CinemaApiClient
import anystream.models.api.CinemaMode
import anystream.models.api.CinemaVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

const val CINEMA_MODE = "Cinema mode"
const val CINEMA_MODE_DESCRIPTION = "Plays up to three trailers of movies you haven't watched before a movie"

val CinemaVideo.title: String get() = movieTitle ?: "Your movie starts soon"
val CinemaVideo.subtitle: String? get() = if (movieTitle != null) "Trailer" else null

data class CinemaSettings(
    /** What the server has stored, so a choice that can't be saved is never shown. */
    val isOn: Boolean,
    val isSaving: Boolean,
    val hasFailedToSave: Boolean,
    val onChange: (Boolean) -> Unit,
)

/** Null until they are loaded, and always for older servers and users without a library. */
@Composable
fun rememberCinemaSettings(cinema: CinemaApiClient): CinemaSettings? {
    val scope = rememberCoroutineScope()
    var saved by remember { mutableStateOf<CinemaMode?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var hasFailedToSave by remember { mutableStateOf(false) }

    LaunchedEffect(cinema) {
        try {
            saved = cinema.getMode()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The other settings can still be changed.
        }
    }
    return CinemaSettings(
        isOn = (saved ?: return null).isOn,
        isSaving = isSaving,
        hasFailedToSave = hasFailedToSave,
        onChange = { isOn ->
            if (!isSaving && isOn != saved?.isOn) {
                isSaving = true
                hasFailedToSave = false
                scope.launch {
                    try {
                        // Leaving the screen right after a choice must not discard it.
                        saved = withContext(NonCancellable) { cinema.updateMode(CinemaMode(isOn)) }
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
