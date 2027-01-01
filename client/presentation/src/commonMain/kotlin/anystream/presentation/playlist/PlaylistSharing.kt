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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.api.Notification
import anystream.models.api.Playlist
import anystream.models.api.PlaylistPeople
import anystream.models.api.PlaylistPerson
import anystream.models.api.PlaylistRight
import anystream.presentation.music.REFETCH_DEBOUNCE
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** Whose playlist it is, and what the user may do with it. */
data class PlaylistSharingModel(
    /** Only the owner renames, shares and deletes it, all others can leave it. */
    val isOwn: Boolean = true,
    /** Whether the user may add, move and remove titles. */
    val canEdit: Boolean = true,
    /** See [sharingLabel]. */
    val label: String? = null,
    val onShare: () -> Unit = {},
    val onLeave: () -> Unit = {},
    /** Null while the user doesn't choose who sees it. */
    val people: PlaylistPeopleModel? = null,
)

/** To choose who sees a playlist of the user. */
data class PlaylistPeopleModel(
    /** Null until they are loaded. */
    val people: List<PlaylistPerson>? = null,
    /** Whether [onInvite] can be used for somebody outside of the household. */
    val canInvite: Boolean = false,
    /** What failed. */
    val message: String? = null,
    val onSetRight: (UserId, PlaylistRight?) -> Unit = { _, _ -> },
    val onInvite: (username: String) -> Unit = {},
    val onDismiss: () -> Unit = {},
)

/** What can be chosen for a person, null takes the playlist back. */
val playlistRightOptions: List<Pair<PlaylistRight?, String>> =
    listOf(null to "Not shared", PlaylistRight.VIEW to "Can view", PlaylistRight.EDIT to "Can edit")

/** Who shares the playlist with the user, or that others see it. Null for one that only the user sees. */
val Playlist.sharingLabel: String?
    get() = ownerName?.let { "From $it" } ?: "Shared".takeIf { isShared }

/** With what the user has changed and the server doesn't know yet. */
internal fun Playlist.with(
    name: String,
    size: Int,
) = Playlist(id, name, size, ownerName = ownerName, canEdit = canEdit, isShared = isShared)

/** @param onLeft once the playlist isn't shared with the user anymore. */
@Composable
internal fun producePlaylistSharing(
    client: AnyStreamClient,
    playlist: Playlist,
    onLeft: () -> Unit,
    onFailure: (message: String) -> Unit,
): PlaylistSharingModel {
    val scope = rememberCoroutineScope()
    var isSharing by remember { mutableStateOf(false) }
    return PlaylistSharingModel(
        isOwn = playlist.ownerName == null,
        canEdit = playlist.canEdit,
        label = playlist.sharingLabel,
        onShare = { isSharing = true },
        onLeave = {
            scope.launch {
                try {
                    client.playlistPeople.leave(playlist.id)
                    onLeft()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    onFailure("Couldn't leave the playlist.")
                }
            }
        },
        people = if (isSharing) producePeople(client, playlist.id, onDismiss = { isSharing = false }) else null,
    )
}

@Composable
private fun producePeople(
    client: AnyStreamClient,
    id: UserListId,
    onDismiss: () -> Unit,
): PlaylistPeopleModel {
    val scope = rememberCoroutineScope()
    val requests = remember { Mutex() }
    var loads by remember { mutableIntStateOf(0) }
    var response by remember { mutableStateOf<PlaylistPeople?>(null) }

    // Without what was changed here and the server hasn't accepted yet.
    var confirmed by remember { mutableStateOf<PlaylistPeople?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(loads) {
        try {
            val loaded = requests.withLock { client.playlistPeople.get(id) }
            confirmed = loaded
            response = loaded
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            message = message ?: "Couldn't load who can see this playlist."
        }
    }

    fun submit(
        failureMessage: (Throwable) -> String,
        onFailed: () -> Unit = {},
        request: suspend () -> Unit,
    ) {
        message = null
        // Closing the dialog doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                try {
                    requests.withLock { request() }
                } catch (e: Throwable) {
                    onFailed()
                    message = failureMessage(e)
                }
                loads += 1
            }
        }
    }
    return PlaylistPeopleModel(
        people = response?.people,
        canInvite = response?.canInvite == true,
        message = message,
        onSetRight = { userId, right ->
            response = response?.with(userId, right)
            submit(
                failureMessage = { "Couldn't change who can see this playlist." },
                onFailed = {
                    val former = confirmed?.people?.find { it.id == userId }
                    val shown = response?.people?.find { it.id == userId }
                    // Another change can be waiting already.
                    if (former != null && shown?.right == right) response = response?.with(userId, former.right)
                },
            ) {
                client.playlistPeople.setRight(id, userId, right)
                confirmed = confirmed?.with(userId, right)
            }
        },
        onInvite = { username ->
            submit({ if (it.isNotFound) "There's no user named $username." else "Couldn't share the playlist." }) {
                client.playlistPeople.invite(id, username)
            }
        },
        onDismiss = onDismiss,
    )
}

private fun PlaylistPeople.with(
    userId: UserId,
    right: PlaylistRight?,
) = copy(people = people.map { if (it.id == userId) it.copy(right = right) else it })

/** Calls [onChange] when somebody has changed the playlist with [playlistId] or, without it, any that the user sees. */
@Composable
internal fun PlaylistChangesEffect(
    client: AnyStreamClient,
    playlistId: UserListId? = null,
    onChange: () -> Unit,
) {
    val currentOnChange by rememberUpdatedState(onChange)
    LaunchedEffect(client, playlistId) {
        client.notifications.notifications
            .filter { change ->
                change is Notification.SessionReady ||
                    change == Notification.ResyncRequired ||
                    (change is Notification.PlaylistChanged && (playlistId == null || change.playlistId == playlistId))
            }.debounce(REFETCH_DEBOUNCE)
            .collect { currentOnChange() }
    }
}

private val Throwable.isNotFound: Boolean
    get() = (this as? AnyStreamClientException)?.response?.status == HttpStatusCode.NotFound
