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
package anystream.presentation.media

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import anystream.client.AnyStreamClient
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PersonalRating
import anystream.models.UserMediaState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.concurrent.Volatile
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Sends what a user changes about their titles, one after the other. It outlives the screens, which show a change at
 * once and until they have loaded something newer.
 */
@Stable
class WatchedChanges(
    private val client: AnyStreamClient,
    private val scope: CoroutineScope,
    private val onPlay: (MediaLinkId) -> Unit = {},
) {
    internal class Entry(
        val change: MediaCardAction.Change,
        val time: Instant = Clock.System.now(),
    ) {
        /** The revision that contains it, null until it was saved. */
        @Volatile
        var revision: Int? = null
    }

    private val entries = mutableStateListOf<Entry>()

    // Quick changes of the same title have to arrive in order.
    private val requests = Mutex()

    /** Counts what was saved. Whatever is loaded from now on contains it. */
    @Volatile
    internal var revision = 0
        private set

    /** The [revision] after which nothing was left to send, a reason to load again. */
    internal var settledRevision by mutableIntStateOf(0)
        private set

    /** A change that failed and was undone. */
    internal var message by mutableStateOf<String?>(null)

    /** What was removed last, as long as it can be undone. */
    internal var removal by mutableStateOf<MediaCardAction.RemoveFromWatching?>(null)

    internal fun submit(change: MediaCardAction.Change) {
        val entry = Entry(change)
        entries += entry
        enqueue { send(entry) }
    }

    internal fun undoRemoval() {
        val change = removal ?: return
        removal = null
        enqueue {
            try {
                client.library.restoreToWatching(change.metadataId)
                reload()
            } catch (_: Throwable) {
                message = "Couldn't undo that."
            }
        }
    }

    /** Which episodes these are is only known by the server. */
    internal fun markPreviousWatched(
        episodeId: MetadataId,
        onFinished: (isSaved: Boolean) -> Unit,
    ) = enqueue {
        val isSaved = try {
            client.library.setPreviousWatched(episodeId)
            reload()
            true
        } catch (_: Throwable) {
            false
        }
        onFinished(isSaved)
    }

    private fun enqueue(request: suspend () -> Unit) {
        val userId = client.user.authedUser()?.id
        // Closing the app's window doesn't take it back.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(NonCancellable) {
                requests.withLock {
                    // Someone else may have signed in while it was waiting.
                    if (client.user.authedUser()?.id == userId) request()
                }
            }
        }
    }

    private suspend fun send(entry: Entry) {
        try {
            when (val change = entry.change) {
                is MediaCardAction.SetWatched -> client.library.setWatched(change.metadataId, change.isWatched)

                is MediaCardAction.SetInWatchlist -> client.library.setInWatchlist(change.metadataId, change.isInWatchlist)

                is MediaCardAction.SetRating -> client.library.setRating(change.metadataId, change.rating)

                is MediaCardAction.RemoveFromWatching -> client.library.removeFromWatching(change.metadataId)

                // Marking a title as what it already is only forgets its position.
                is MediaCardAction.StartOver -> client.library.setWatched(change.metadataId, change.isWatched)
            }
            entry.revision = revision + 1
            revision += 1
            when (val change = entry.change) {
                is MediaCardAction.RemoveFromWatching -> removal = change
                is MediaCardAction.StartOver -> onPlay(change.mediaLinkId)
                else -> Unit
            }
        } catch (_: Throwable) {
            entries -= entry
            message = entry.change.failureMessage
        }
        settle()
    }

    /** Something else has changed on the server, like positions. */
    internal fun reload() {
        revision += 1
        settle()
    }

    private fun settle() {
        if (entries.all { it.revision != null }) settledRevision = revision
    }

    /** What was watched or forgotten and isn't contained in something that was loaded at [revision]. */
    internal fun since(revision: Int): List<Entry> =
        allSince(revision).filter {
            it.change is MediaCardAction.SetWatched ||
                it.change is MediaCardAction.RemoveFromWatching ||
                it.change is MediaCardAction.StartOver
        }

    /** Like [since], whether titles were added to the watchlist or removed. */
    internal fun watchlistSince(revision: Int): Map<MetadataId, Boolean> =
        allSince(revision)
            .mapNotNull { it.change as? MediaCardAction.SetInWatchlist }
            .associate { it.metadataId to it.isInWatchlist }

    /** Like [since], the ratings of titles. */
    internal fun ratingsSince(revision: Int): Map<MetadataId, PersonalRating> =
        allSince(revision)
            .mapNotNull { it.change as? MediaCardAction.SetRating }
            .associate { it.metadataId to PersonalRating(it.rating) }

    private fun allSince(revision: Int): List<Entry> = entries.filter { entry -> entry.revision.let { it == null || it > revision } }
}

internal val List<WatchedChanges.Entry>.changedIds: Set<MetadataId>
    get() = mapTo(mutableSetOf()) { it.change.metadataId }

/** Older servers send no states, which has to stay visible. */
internal fun List<WatchedChanges.Entry>.applyTo(states: Map<MetadataId, UserMediaState>): Map<MetadataId, UserMediaState> {
    if (states.isEmpty()) return states
    return fold(states) { changed, entry ->
        val id = entry.change.metadataId
        changed + (id to entry.applyTo(changed[id] ?: UserMediaState()))
    }
}

internal fun WatchedChanges.Entry.applyTo(state: UserMediaState): UserMediaState =
    when (change) {
        is MediaCardAction.SetWatched -> when {
            // How many episodes a show has is only known after loading it again.
            !change.isWatched -> UserMediaState()

            state.unwatchedCount != null -> UserMediaState(unwatchedCount = 0)

            else -> UserMediaState(watchedAt = time)
        }

        is MediaCardAction.RemoveFromWatching, is MediaCardAction.StartOver -> state.withoutPosition()

        is MediaCardAction.SetInWatchlist, is MediaCardAction.SetRating -> state
    }

/** Shows still have the episodes that were watched. */
private fun UserMediaState.withoutPosition(): UserMediaState =
    copy(progress = null, isPartlyWatched = isPartlyWatched && unwatchedCount != null)

private val MediaCardAction.Change.failureMessage: String
    get() = when (this) {
        is MediaCardAction.SetWatched -> if (isWatched) "Couldn't mark as watched." else "Couldn't mark as unwatched."
        is MediaCardAction.SetInWatchlist -> "Couldn't ${if (isInWatchlist) "add it to" else "remove it from"} your watchlist."
        is MediaCardAction.SetRating -> "Couldn't save your rating."
        is MediaCardAction.RemoveFromWatching -> "Couldn't remove it from Continue watching."
        is MediaCardAction.StartOver -> "Couldn't start over."
    }
