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
package anystream.android

import android.content.Context
import androidx.core.content.edit
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import anystream.client.AnyStreamClient
import anystream.models.MetadataId
import anystream.ui.launcher.WatchNextEntry
import anystream.ui.launcher.toWatchNext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.seconds

private const val NAME = "continue-watching"
private const val SHOWN_FOR_KEY = "user"
private const val PICTURE_WIDTH = 240
private val PICTURE_TIMEOUT = 5.seconds
private val SERVER_TIMEOUT = 10.seconds

/** Loads what the widget shows. It also runs without a connection, as nothing of another user may stay there. */
class ContinueWatchingWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val client = (context.applicationContext as App).appGraph.client

    override suspend fun doWork(): Result {
        val preferences = applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        val userId = client.user.authedUser()?.id
        if (userId == null || preferences.getString(SHOWN_FOR_KEY, null) != userId.value) {
            show(emptyList())
            preferences.edit { putString(SHOWN_FOR_KEY, userId?.value) }
        }
        if (userId == null) return Result.success()
        // Without the server everything stays as it is.
        val entries = client.findContinueWatching()?.take(ContinueWatchingWidget.findRowCount(applicationContext))
            ?: return Result.success()
        val pictures = loadPictures(entries)
        if (client.user.authedUser()?.id != userId) return Result.retry()
        show(entries, pictures)
        return Result.success()
    }

    private fun show(
        entries: List<WatchNextEntry>,
        pictures: Map<MetadataId, ByteArray> = emptyMap(),
    ) = ContinueWatchingWidget.show(applicationContext, entries, pictures, client.core.serverUrl)

    private suspend fun loadPictures(entries: List<WatchNextEntry>): Map<MetadataId, ByteArray> =
        coroutineScope {
            entries
                .map { it.artworkId }
                .distinct()
                .map { id ->
                    async {
                        try {
                            withTimeoutOrNull(PICTURE_TIMEOUT) { client.images.load("backdrop", id, PICTURE_WIDTH) }?.let { id to it }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            // Many titles have none.
                            null
                        }
                    }
                }.awaitAll()
                .filterNotNull()
                .toMap()
        }

    companion object {
        /** Does nothing as long as there is no widget. */
        fun refresh(context: Context) {
            if (ContinueWatchingWidget.findIds(context).isEmpty()) return
            val request = OneTimeWorkRequestBuilder<ContinueWatchingWorker>().build()
            WorkManager.getInstance(context).enqueueUniqueWork(NAME, ExistingWorkPolicy.REPLACE, request)
        }
    }
}

/** What was watched last comes first. Null when the server can't be asked. */
internal suspend fun AnyStreamClient.findContinueWatching(): List<WatchNextEntry>? {
    if (user.authedUser() == null) return null
    // It is read in the background when the app starts.
    withTimeoutOrNull(SERVER_TIMEOUT) { core.serverUrlFlow.filterNotNull().first() } ?: return null
    return try {
        library.getHomeData().toWatchNext()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        println("[continue-watching] failed to load: $e")
        null
    }
}
