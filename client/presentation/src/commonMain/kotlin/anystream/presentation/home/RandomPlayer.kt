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
package anystream.presentation.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import anystream.client.api.LibraryApiClient
import anystream.models.LibraryId
import anystream.models.LibraryQuery
import anystream.models.MediaLinkId
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Plays something that the server chooses by chance. */
class RandomPlayer internal constructor(
    private val library: LibraryApiClient,
    private val scope: CoroutineScope,
    private val onPlay: (MediaLinkId) -> Unit,
    private val onMessage: (String) -> Unit,
) {
    private var job: Job? = null

    /** @param libraryId null for all libraries. */
    fun play(
        libraryId: LibraryId? = null,
        query: LibraryQuery = LibraryQuery(),
    ) {
        if (job?.isActive == true) return
        job = scope.launch {
            try {
                val file = library.findRandomTitle(libraryId, query).mediaLinkId
                if (file != null) return@launch onPlay(file)
                onMessage(
                    when {
                        query.watched == true -> "Nothing you have watched matches."
                        libraryId == null -> "There is nothing left that you haven't watched."
                        else -> "Nothing here that you haven't watched matches."
                    },
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: NoTransformationFoundException) {
                // Older servers answer unknown paths with the web client.
                onMessage("This server can't choose something to play yet.")
            } catch (_: Throwable) {
                onMessage("Couldn't choose something to play. Check your connection and try again.")
            }
        }
    }
}

@Composable
fun rememberRandomPlayer(
    library: LibraryApiClient,
    onPlay: (MediaLinkId) -> Unit,
    onMessage: (String) -> Unit,
): RandomPlayer {
    val scope = rememberCoroutineScope()
    val currentOnPlay by rememberUpdatedState(onPlay)
    val currentOnMessage by rememberUpdatedState(onMessage)
    return remember(library, scope) { RandomPlayer(library, scope, { currentOnPlay(it) }, { currentOnMessage(it) }) }
}
