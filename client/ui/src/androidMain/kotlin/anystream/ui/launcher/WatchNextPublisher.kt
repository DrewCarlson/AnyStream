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
package anystream.ui.launcher

import android.content.ContentUris
import android.content.Context
import android.os.Build
import androidx.tvprovider.media.tv.TvContractCompat.WatchNextPrograms
import androidx.tvprovider.media.tv.WatchNextProgram
import anystream.client.AnyStreamClient
import anystream.client.SessionDataStore
import anystream.models.MetadataId
import anystream.ui.util.isTelevision
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val ARTWORK_WIDTH = 640
private val ARTWORK_TIMEOUT = 5.seconds
private const val PUBLISHED_FOR_KEY = "launcher_user"

/** Shows what the user can continue in the launcher of a TV, and nothing of who used it before. */
@SingleIn(AppScope::class)
@Inject
class WatchNextPublisher(
    private val context: Context,
    private val client: AnyStreamClient,
    private val dataStore: SessionDataStore,
) {
    private val channel = ContinueWatchingChannel(context, client)
    private val refreshes = MutableStateFlow(0)
    private val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
        val userIds = client.user.user
            .map { it?.id }
            .distinctUntilChanged()
        combine(userIds, refreshes) { userId, _ -> userId }.collectLatest { userId ->
            try {
                // Not only once the next one is loaded, or without the server the wrong ones would stay.
                val isOwn = !isOfSomeoneElse(dataStore.read(PUBLISHED_FOR_KEY), userId) || publish(emptyList())
                if (userId == null) return@collectLatest
                // Otherwise the next refresh empties them again.
                if (isOwn) dataStore.write(PUBLISHED_FOR_KEY, userId.value)
                publish(client.library.getHomeData().toWatchNext())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without the server everything stays as it is.
                println("[launcher] failed to update watch next: $e")
            }
        }
    }

    /** Has to be called when the app is opened, and when it is left as the user can have watched something. */
    fun refresh() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || !context.packageManager.isTelevision) return
        refreshes.update { it + 1 }
        job.start()
    }

    /** @return false when the row or the channel can still have other titles. */
    private suspend fun publish(entries: List<WatchNextEntry>): Boolean {
        loadArtwork(entries.map(WatchNextEntry::artworkId).toSet())
        // Some TVs have only one of them, which must not depend on the other.
        return listOf(this::publishRow, channel::publish)
            .map { publishTo ->
                try {
                    publishTo(entries)
                    true
                } catch (e: Exception) {
                    println("[launcher] failed to update a row: $e")
                    false
                }
            }.all { it }
    }

    private fun publishRow(entries: List<WatchNextEntry>) {
        val changes = findWatchNextChanges(findRows(), entries)
        val now = Clock.System.now()
        val resolver = context.contentResolver
        changes.removed.forEach { resolver.delete(uriOf(it), null, null) }
        changes.updated.forEach { (rowId, entry) ->
            resolver.update(uriOf(rowId), createProgram(entry, entry.watchedAt).toContentValues(), null, null)
        }
        changes.added.forEachIndexed { index, entry ->
            // Older servers don't tell when a show was watched, but the last one comes first.
            val engagedAt = entry.watchedAt ?: (now - index.seconds)
            resolver.insert(WatchNextPrograms.CONTENT_URI, createProgram(entry, engagedAt).toContentValues())
        }
    }

    private fun uriOf(rowId: Long) = ContentUris.withAppendedId(WatchNextPrograms.CONTENT_URI, rowId)

    /** Only those of this app. */
    private fun findRows(): List<WatchNextRow> {
        val rows = mutableListOf<WatchNextRow>()
        context.contentResolver.query(WatchNextPrograms.CONTENT_URI, WatchNextProgram.PROJECTION, null, null, null)?.use { cursor ->
            while (cursor.moveToNext()) {
                val program = WatchNextProgram.fromCursor(cursor)
                rows += WatchNextRow(
                    rowId = program.id,
                    id = program.internalProviderId,
                    isVisible = program.isBrowsable,
                    engagedAt = Instant.fromEpochMilliseconds(program.lastEngagementTimeUtcMillis),
                )
            }
        }
        return rows
    }

    private suspend fun loadArtwork(ids: Set<MetadataId>) =
        coroutineScope {
            WatchNextArtwork.retain(context, ids)
            ids
                .filter { WatchNextArtwork.find(context, it) == null }
                .map { id ->
                    async {
                        try {
                            withTimeoutOrNull(ARTWORK_TIMEOUT) { client.images.load("backdrop", id, ARTWORK_WIDTH) }
                                ?.let { WatchNextArtwork.store(context, id, it) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Many titles have none.
                        }
                    }
                }.awaitAll()
        }

    /** @param engagedAt null keeps what is stored. */
    private fun createProgram(
        entry: WatchNextEntry,
        engagedAt: Instant?,
    ): WatchNextProgram {
        val isNext = entry.position == null
        val builder = WatchNextProgram
            .Builder()
            .setWatchNextType(if (isNext) WatchNextPrograms.WATCH_NEXT_TYPE_NEXT else WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        builder.describe(entry, context, client.core.serverUrl)
        engagedAt?.let { builder.setLastEngagementTimeUtcMillis(it.toEpochMilliseconds()) }
        return builder.build()
    }

    companion object {
        const val ACTION_RESUME = "anystream.action.RESUME"
    }
}
