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
package anystream.presentation.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import anystream.client.api.UserPlaylistsApiClient
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.models.MetadataId
import anystream.models.api.Playlist
import io.ktor.client.call.NoTransformationFoundException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Loads the playlists of the user, who then chooses one for [mediaId].
 *
 * @param titlesName what several added titles are called.
 * @param onDismiss once nothing is left to choose. The title is added in the background.
 */
@Composable
internal fun producePlaylistPicker(
    playlists: UserPlaylistsApiClient,
    mediaId: MetadataId,
    isOpen: Boolean,
    onDismiss: () -> Unit,
    onFeedback: (CommandFeedback) -> Unit,
    titlesName: String = "episodes",
): PlaylistPickerModel? {
    val scope = rememberCoroutineScope()
    if (!isOpen) return null

    fun addTo(
        name: String,
        findPlaylist: suspend () -> Playlist,
    ) {
        onDismiss()
        // Leaving the screen doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                val feedback = try {
                    addedFeedback(name, playlists.add(findPlaylist().id, mediaId), titlesName)
                } catch (_: Throwable) {
                    CommandFeedback("Couldn't add to $name", "Check your connection and try again.", FeedbackLevel.Error)
                }
                onFeedback(feedback)
            }
        }
    }

    val model by produceState(PlaylistPickerModel(playlists.all.value?.filter(Playlist::canEdit))) {
        value = try {
            PlaylistPickerModel(playlists.all.get().filter(Playlist::canEdit))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            if (value.playlists != null) value else PlaylistPickerModel(failure = e.playlistFailure("Couldn't load your playlists."))
        }
    }
    return model.copy(
        onSelect = { addTo(it.name) { it } },
        onCreate = { name -> addTo(name) { playlists.create(name) } },
        onDismiss = onDismiss,
    )
}

private fun addedFeedback(
    name: String,
    added: Int,
    titlesName: String,
): CommandFeedback =
    when (added) {
        0 -> CommandFeedback("Everything is already in $name", level = FeedbackLevel.Info)
        1 -> CommandFeedback("Added to $name", level = FeedbackLevel.Success)
        else -> CommandFeedback("Added $added $titlesName to $name", level = FeedbackLevel.Success)
    }

/** Older servers answer unknown paths with the web client. */
internal fun Throwable.playlistFailure(message: String): String =
    if (this is NoTransformationFoundException) "Update your server to use playlists." else message
