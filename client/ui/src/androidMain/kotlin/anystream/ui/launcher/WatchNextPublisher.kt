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
import android.content.Intent
import android.os.Build
import androidx.core.net.toUri
import androidx.tvprovider.media.tv.TvContractCompat.PreviewPrograms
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
    private val refreshes = MutableStateFlow(0)
    private val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch(start = CoroutineStart.LAZY) {
        val userIds = client.user.user
            .map { it?.id }
            .distinctUntilChanged()
        combine(userIds, refreshes) { userId, _ -> userId }.collectLatest { userId ->
            try {
                // Not only once the next one is loaded, or without the server the wrong ones would stay.
                if (isOfSomeoneElse(dataStore.read(PUBLISHED_FOR_KEY), userId)) publish(emptyList())
                if (userId == null) return@collectLatest
                dataStore.write(PUBLISHED_FOR_KEY, userId.value)
                publish(client.library.getHomeData().toWatchNext())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Without the server everything stays as it is, and some TVs have no such row.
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

    private suspend fun publish(entries: List<WatchNextEntry>) {
        loadArtwork(entries.map(WatchNextEntry::artworkId).toSet())
        val changes = findWatchNextChanges(findRows(), entries)
        val now = Clock.System.now()
        val resolver = context.contentResolver
        changes.removed.forEach { resolver.delete(uriOf(it), null, null) }
        changes.updated.forEach { (rowId, entry) ->
            resolver.update(uriOf(rowId), createProgram(entry, entry.position?.updatedAt).toContentValues(), null, null)
        }
        changes.added.forEachIndexed { index, entry ->
            // The server doesn't tell when the show was watched, but the last one comes first.
            val engagedAt = entry.position?.updatedAt ?: (now - index.seconds)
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
        val position = entry.position
        val builder = WatchNextProgram
            .Builder()
            .setType(if (entry.episode == null) PreviewPrograms.TYPE_MOVIE else PreviewPrograms.TYPE_TV_EPISODE)
            .setWatchNextType(if (position == null) WatchNextPrograms.WATCH_NEXT_TYPE_NEXT else WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            .setInternalProviderId(entry.id.value)
            .setTitle(entry.title)
            .setDescription(entry.overview)
            .setLastPlaybackPositionMillis(position?.position?.inWholeMilliseconds?.toInt() ?: 0)
            .setDurationMillis(position?.runtime?.inWholeMilliseconds?.toInt() ?: 0)
            .setPosterArtAspectRatio(PreviewPrograms.ASPECT_RATIO_16_9)
            .setIntent(createIntent(entry.id))
        WatchNextArtwork.find(context, entry.artworkId)?.let(builder::setPosterArtUri)
        engagedAt?.let { builder.setLastEngagementTimeUtcMillis(it.toEpochMilliseconds()) }
        entry.episode?.let { builder.setSeasonNumber(it.seasonNumber).setEpisodeNumber(it.number).setEpisodeTitle(it.name) }
        return builder.build()
    }

    /** Names the activity, so links in web pages can't have the same [ACTION_RESUME]. */
    private fun createIntent(id: MetadataId): Intent {
        val link = createResumeLink(id, client.core.serverUrl)
        val launcher = context.packageManager.getLeanbackLaunchIntentForPackage(context.packageName)
        return Intent(ACTION_RESUME, link.toUrl().toUri()).setComponent(launcher?.component)
    }

    companion object {
        const val ACTION_RESUME = "anystream.action.RESUME"
    }
}
