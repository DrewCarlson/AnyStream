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

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import anystream.models.MetadataId
import anystream.presentation.newepisodes.NewEpisodesNotice
import anystream.presentation.newepisodes.toNotices
import anystream.routing.DeepLink
import anystream.routing.toServerAddress
import anystream.ui.util.isTelevision
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val NAME = "new-episodes"
private const val INTERVAL_HOURS = 4L
private const val NOTIFICATION_ID = 1

/** Asks the server for new episodes of followed shows, as it can't reach a closed app. */
class NewEpisodesWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val client = (context.applicationContext as App).appGraph.client

    override suspend fun doWork(): Result {
        try {
            findNewEpisodes()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The server is away or an older one, the next time is soon enough.
            println("[new-episodes] failed to load: $e")
        }
        return Result.success()
    }

    private suspend fun findNewEpisodes() {
        val userId = client.user.authedUser()?.id ?: return
        // It is read in the background when the app starts.
        withTimeoutOrNull(10.seconds) {
            client.core.serverUrlFlow
                .filterNotNull()
                .first()
        } ?: return
        val episodes = client.newEpisodes.get().episodes
        if (client.user.authedUser()?.id != userId) return
        val newest = episodes.maxOfOrNull { it.arrivedAt.toEpochMilliseconds() } ?: 0
        val preferences = applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)
        // The first time only finds out what is there already.
        val last = preferences.getLong(userId.value, Long.MAX_VALUE)
        if (newest == last) return
        preferences.edit { putLong(userId.value, if (last == Long.MAX_VALUE) newest else maxOf(last, newest)) }
        show(episodes.toNotices(since = Instant.fromEpochMilliseconds(last)))
    }

    // Without the permission notifications aren't enabled.
    @SuppressLint("MissingPermission")
    private fun show(notices: List<NewEpisodesNotice>) {
        val manager = NotificationManagerCompat.from(applicationContext)
        if (notices.isEmpty() || !manager.areNotificationsEnabled()) return
        val channel = NotificationChannelCompat
            .Builder(NAME, NotificationManagerCompat.IMPORTANCE_DEFAULT)
            .setName("New episodes")
            .build()
        manager.createNotificationChannel(channel)
        notices.forEach { notice ->
            val notification = NotificationCompat
                .Builder(applicationContext, NAME)
                .setSmallIcon(R.drawable.ic_new_episodes)
                .setContentTitle(notice.title)
                .setContentText(notice.text)
                .setContentIntent(createIntent(notice.opens))
                .setAutoCancel(true)
                .build()
            // Replaces the one that is still there for the show.
            manager.notify("$NAME-${notice.showId}", NOTIFICATION_ID, notification)
        }
    }

    private fun createIntent(id: MetadataId): PendingIntent {
        val link = DeepLink(id, client.core.serverUrl?.takeIf { it.toServerAddress() != null })
        val intent = Intent(Intent.ACTION_VIEW, link.toUrl().toUri(), applicationContext, MainActivity::class.java)
        return PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        /** Not on a TV, which has no place for notifications. */
        fun schedule(context: Context) {
            if (context.packageManager.isTelevision) return
            val request = PeriodicWorkRequestBuilder<NewEpisodesWorker>(INTERVAL_HOURS, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        }
    }
}
