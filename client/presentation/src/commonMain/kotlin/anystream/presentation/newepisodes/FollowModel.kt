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
package anystream.presentation.newepisodes

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.util.CommandFeedback
import anystream.client.util.FeedbackLevel
import anystream.models.api.MediaLookupResponse
import anystream.models.api.TvShowResponse
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Whether the user sees the new episodes of a show. */
data class FollowModel(
    val isFollowing: Boolean,
    val onSetFollowing: (Boolean) -> Unit = {},
)

/** Null for everything that can't be followed, and for older servers. */
@Composable
internal fun produceFollow(
    client: AnyStreamClient,
    response: MediaLookupResponse,
    onFeedback: (CommandFeedback) -> Unit,
): FollowModel? {
    val scope = rememberCoroutineScope()
    // A response that was requested before doesn't know it.
    var chosen by remember { mutableStateOf<Boolean?>(null) }
    var isSending by remember { mutableStateOf(false) }
    val show = response as? TvShowResponse ?: return null
    val loaded = show.isFollowing ?: return null

    return FollowModel(
        isFollowing = chosen ?: loaded,
        onSetFollowing = { isFollowing ->
            if (!isSending) {
                val before = chosen
                chosen = isFollowing
                isSending = true
                // Leaving the screen doesn't take it back.
                scope.launch(start = CoroutineStart.UNDISPATCHED) {
                    withContext(NonCancellable) {
                        try {
                            client.newEpisodes.setFollowing(show.tvShow.id, isFollowing)
                        } catch (_: Throwable) {
                            chosen = before
                            val title = if (isFollowing) "Couldn't follow the show" else "Couldn't stop following the show"
                            onFeedback(CommandFeedback(title, "Check your connection and try again.", FeedbackLevel.Error))
                        }
                        isSending = false
                    }
                }
            }
        },
    )
}
