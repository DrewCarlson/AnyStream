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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.api.MusicListensApiClient
import anystream.models.LibraryId
import anystream.models.MetadataId
import anystream.models.api.MusicListensResponse
import anystream.models.api.MusicTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the user has listened to in a library, kept so that returning to it doesn't move anything. */
@Stable
class MusicListensState {
    /** Empty until it was loaded. */
    var content by mutableStateOf(MusicListensResponse())
        private set

    suspend fun refresh(
        client: AnyStreamClient,
        libraryId: LibraryId,
    ) {
        try {
            content = client.musicListens.getListens(libraryId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // The library works without it, and older servers don't have it.
        }
    }
}

/** Plays music that fits to an artist, album or track. */
data class MusicMixModel(
    val isLoading: Boolean = false,
    val onPlay: (from: MetadataId, play: (List<MusicTrack>) -> Unit) -> Unit = { _, _ -> },
    /** Something that failed. */
    val message: String? = null,
    val onMessageShown: () -> Unit = {},
)

@Composable
internal fun produceMusicMix(client: AnyStreamClient): MusicMixModel {
    val scope = rememberCoroutineScope()
    var isLoading by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    return MusicMixModel(
        isLoading = isLoading,
        onPlay = { from, play ->
            if (!isLoading) {
                isLoading = true
                message = null
                scope.launch {
                    try {
                        play(client.musicListens.getMix(from).tracks)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Throwable) {
                        message = "Couldn't make a mix. Try again."
                    } finally {
                        isLoading = false
                    }
                }
            }
        },
        message = message,
        onMessageShown = { message = null },
    )
}

/** Lets the user forget what they have listened to. */
data class ListensRemoval(
    val status: String = "Removes what you played recently and most from your music libraries",
    val onRemove: () -> Unit = {},
)

@Composable
fun rememberListensRemoval(listens: MusicListensApiClient): ListensRemoval {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf<String?>(null) }
    val removal = ListensRemoval(
        onRemove = {
            scope.launch {
                status = try {
                    // Leaving the screen must not keep what the user wanted to hide.
                    withContext(NonCancellable) { listens.deleteListens() }
                    "Your listening history is empty now"
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    "Couldn't clear your listening history. Try again."
                }
            }
        },
    )
    return status?.let { removal.copy(status = it) } ?: removal
}
