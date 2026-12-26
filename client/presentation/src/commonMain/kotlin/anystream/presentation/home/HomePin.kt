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
package anystream.presentation.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClientException
import anystream.client.api.LibraryApiClient
import anystream.models.api.HomeLayout
import anystream.models.api.PinnedRowId
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Whether a collection, playlist or library is a row of the home screen. */
data class HomePin(
    val isPinned: Boolean,
    val onChange: (isPinned: Boolean) -> Unit = {},
) {
    /** What [toggle] does. */
    val label: String get() = if (isPinned) "Remove from home" else "Show on home"

    fun toggle() = onChange(!isPinned)
}

/** Null until it is known, or when the server doesn't tell. */
@Composable
fun rememberHomePin(
    library: LibraryApiClient,
    id: PinnedRowId,
    onFailure: (message: String) -> Unit,
): HomePin? {
    val scope = rememberCoroutineScope()
    var isPinned by remember(id) { mutableStateOf(library.homeLayout.value?.shows(id)) }
    // What the server has.
    var saved by remember(id) { mutableStateOf(isPinned) }
    val saving = remember(id) { Mutex() }
    LaunchedEffect(id) {
        try {
            val known = saved
            val current = library.homeLayout.get().shows(id)
            // The user may have changed it meanwhile.
            if (saved == known && isPinned == known) {
                saved = current
                isPinned = current
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The page is useful without it.
        }
    }

    fun change(pinned: Boolean) {
        isPinned = pinned
        scope.launch {
            try {
                // Leaving the screen doesn't take it back.
                withContext(NonCancellable) { saving.withLock { library.setPinned(id, pinned) } }
                saved = pinned
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // Unless it was changed again meanwhile.
                if (isPinned == pinned) isPinned = saved
                onFailure(e.pinFailure())
            }
        }
    }
    return isPinned?.let { HomePin(it, ::change) }
}

private fun HomeLayout.shows(id: PinnedRowId): Boolean = rows.any { it.id == id.toString() && !it.isHidden }

private fun Throwable.pinFailure(): String =
    if ((this as? AnyStreamClientException)?.response?.status == HttpStatusCode.Conflict) {
        "You can add up to ${PinnedRowId.MAX_COUNT} rows to your home screen. Remove one first."
    } else {
        "Couldn't update your home screen."
    }
