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
package anystream.state

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import anystream.LocalAnyStreamClient
import anystream.components.LocalToaster
import anystream.components.ToastAction
import anystream.components.ToastLevel
import anystream.components.media.count
import anystream.models.MetadataId
import anystream.models.UserMediaState
import anystream.playerMediaLinkId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds

/** What marking is called. */
internal enum class WatchWording(
    val watched: String,
    val unwatched: String,
) {
    TITLES("watched", "unwatched"),
    BOOKS("read", "unread"),
    AUDIOBOOKS("finished", "not started"),
    ;

    fun of(isWatched: Boolean): String = if (isWatched) watched else unwatched
}

/** What the user has watched of the titles on a screen. Changes show at once and are undone when the server refuses them. */
@Stable
internal class WatchStates(
    private val scope: CoroutineScope,
    private val sendWatched: suspend (MetadataId, Boolean) -> Unit,
    private val sendRemoval: suspend (MetadataId) -> Unit,
    private val onFailed: (message: String) -> Unit,
    /** The server knows the counts of the show and what comes next, so the screen should load again. */
    private val onChanged: () -> Unit,
    private val sendRestore: suspend (MetadataId) -> Unit = {},
    /** Offers to undo a removal. */
    private val onRemoved: (title: String, undo: () -> Unit) -> Unit = { _, _ -> },
    val wording: WatchWording = WatchWording.TITLES,
) {
    private var saved by mutableStateOf(emptyMap<MetadataId, UserMediaState>())
    private val changes = mutableStateMapOf<MetadataId, UserMediaState>()
    private val pending = mutableMapOf<MetadataId, UserMediaState>()

    // Two changes of one title must not overtake each other.
    private val requests = Mutex()

    /** Null for older servers, which can't change it either. */
    operator fun get(id: MetadataId): UserMediaState? = changes[id] ?: saved[id]

    /** The titles that were changed since the screen was loaded. */
    val changed: Set<MetadataId> get() = changes.keys

    fun isChanged(id: MetadataId): Boolean = id in changes

    /** Also for a part of the titles, so it doesn't tell anything about earlier changes. */
    fun update(states: Map<MetadataId, UserMediaState>) {
        saved = states
    }

    /** Everything was loaded again, with all changes the server has answered. */
    fun settle() {
        (changes.keys - pending.keys).forEach(changes::remove)
    }

    /** @param affected [id] and what the server marks with it, like the episodes of a season. */
    fun setWatched(
        id: MetadataId,
        title: String,
        isWatched: Boolean,
        affected: Set<MetadataId> = setOf(id),
        wording: WatchWording = this.wording,
    ) {
        change(affected.associateWith { stateAfter(it, isWatched) }, { "Couldn't mark $title as ${wording.of(isWatched)}" }) {
            sendWatched(id, isWatched)
            emptySet()
        }
    }

    /** @param send returns the titles that the server couldn't change, only those are undone. */
    fun setWatched(
        ids: Set<MetadataId>,
        isWatched: Boolean,
        send: suspend () -> Set<MetadataId>,
    ) {
        change(
            states = ids.associateWith { stateAfter(it, isWatched) },
            failure = { "Couldn't mark ${count(it, "title")} as ${wording.of(isWatched)}" },
            request = send,
        )
    }

    private fun stateAfter(
        id: MetadataId,
        isWatched: Boolean,
    ): UserMediaState {
        val unwatchedCount = this[id]?.unwatchedCount
        return if (isWatched) {
            UserMediaState(watchedAt = Clock.System.now(), unwatchedCount = unwatchedCount?.let { 0 })
        } else {
            // Keeps the count until the server sends the new one.
            UserMediaState(unwatchedCount = unwatchedCount?.takeIf { it > 0 })
        }
    }

    /** [id] is a movie or show. */
    fun removeFromWatching(
        id: MetadataId,
        title: String,
    ) {
        val current = this[id] ?: UserMediaState()
        // Shows still have the episodes that were watched.
        val state = current.copy(progress = null, isPartlyWatched = current.isPartlyWatched && current.unwatchedCount != null)
        change(mapOf(id to state), { "Couldn't remove $title" }) {
            sendRemoval(id)
            onRemoved(title) { restoreToWatching(id, title) }
            emptySet()
        }
    }

    private fun restoreToWatching(
        id: MetadataId,
        title: String,
    ) {
        change(mapOf(id to (this[id] ?: UserMediaState())), { "Couldn't restore $title" }) {
            sendRestore(id)
            emptySet()
        }
    }

    /** @param request returns the titles that weren't changed, and [failure] a message for their number. */
    private fun change(
        states: Map<MetadataId, UserMediaState>,
        failure: (count: Int) -> String,
        request: suspend () -> Set<MetadataId>,
    ) {
        changes += states
        pending += states
        scope.launch {
            val unchanged = try {
                requests.withLock { request() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                states.keys
            }
            states.forEach { (id, state) ->
                if (pending[id] === state) pending.remove(id)
                if (id in unchanged && changes[id] === state) changes.remove(id)
            }
            if (unchanged.isNotEmpty()) onFailed(failure(unchanged.size))
            if (unchanged.size < states.size) onChanged()
        }
    }
}

/** @param load is another value after every successful load of the whole screen. */
@Composable
internal fun rememberWatchStates(
    states: Map<MetadataId, UserMediaState>,
    load: Any,
    onChanged: () -> Unit,
    wording: WatchWording = WatchWording.TITLES,
): WatchStates {
    val client = LocalAnyStreamClient.current
    val toaster = LocalToaster.current
    val currentOnChanged by rememberUpdatedState(onChanged)
    val watchStates = remember(client, toaster) {
        WatchStates(
            // Leaving the screen must not cancel a change.
            scope = MainScope(),
            sendWatched = client.library::setWatched,
            sendRemoval = client.library::removeFromWatching,
            onFailed = { toaster.show(it, ToastLevel.Error, "Check your connection and try again.") },
            onChanged = { currentOnChanged() },
            sendRestore = client.library::restoreToWatching,
            onRemoved = { title, undo ->
                toaster.show("Removed from Continue watching", detail = title, action = ToastAction("Undo", onClick = undo))
            },
            wording = wording,
        ).apply { update(states) }
    }
    DisposableEffect(watchStates, states) {
        watchStates.update(states)
        onDispose { }
    }
    DisposableEffect(watchStates, load) {
        watchStates.settle()
        onDispose { }
    }
    return watchStates
}

/** The position and what comes next have changed after watching something. */
@Composable
internal fun PlaybackEndEffect(action: () -> Unit) {
    val currentAction by rememberUpdatedState(action)
    LaunchedEffect(Unit) {
        // Episodes can be left without closing the player.
        playerMediaLinkId.drop(1).collectLatest {
            // The player sends the last position while it closes.
            delay(1.seconds)
            currentAction()
        }
    }
}
