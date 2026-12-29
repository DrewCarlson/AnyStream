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

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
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
import anystream.models.UserId
import anystream.models.api.toServerAddress
import anystream.presentation.household.findHouseholdNotice
import anystream.presentation.newepisodes.NewEpisodesNotice
import anystream.presentation.newepisodes.toNotices
import anystream.presentation.requests.findRequestNotice
import anystream.routing.DeepLink
import anystream.routing.Routes
import anystream.ui.util.isTelevision
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit
import kotlin.time.Instant

/** Also of the channel for new episodes. */
private const val NAME = "new-episodes"
private const val REQUESTS = "requests"
private const val HOUSEHOLD = "household"
private const val INTERVAL_HOURS = 4L
private const val NOTIFICATION_ID = 1

/** Asks the server for new episodes of followed shows and for news about requests and the household, as it can't reach a closed app. */
class NewEpisodesWorker(
    context: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(context, parameters) {
    private val app = context.applicationContext as App
    private val client = app.appGraph.client

    override suspend fun doWork(): Result {
        val userId = client.user.authedUser()?.id
        if (userId != null && client.core.serverUrl != null) {
            attempt("new-episodes") { findNewEpisodes(userId) }
            attempt("requests") { findRequestNews(userId) }
            attempt("household") { findHouseholdNews(userId) }
        }
        return Result.success()
    }

    private suspend fun attempt(
        name: String,
        task: suspend () -> Unit,
    ) {
        try {
            task()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The server is away or an older one, the next time is soon enough.
            println("[$name] failed to load: $e")
        }
    }

    private suspend fun findNewEpisodes(userId: UserId) {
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

    private suspend fun findRequestNews(userId: UserId) {
        // Without the permission the app tells it when it is opened.
        if (app.isVisible || !canNotify(REQUESTS, "Requests")) return
        val notice = findRequestNotice(client, userId, onAllSeen = { cancelRequestNews(applicationContext) }) ?: return
        if (app.isVisible) return
        val route = notice.opens
        val intent = if (route is Routes.Details) createLink(route.metadataId) else createIntent(ACTION_REQUESTS)
        notify(REQUESTS, REQUESTS, notice.title, notice.text, intent)
        client.shownRequestNews.write(userId, notice.until)
    }

    private suspend fun findHouseholdNews(userId: UserId) {
        if (app.isVisible || !canNotify(HOUSEHOLD, "Household")) return
        val notice = findHouseholdNotice(client, userId, onAllAnswered = { cancelHouseholdNews(applicationContext) }) ?: return
        if (app.isVisible) return
        notify(HOUSEHOLD, HOUSEHOLD, notice.title, notice.text, createIntent(ACTION_HOUSEHOLD))
        client.shownHouseholdNews.write(userId, notice.until)
    }

    private fun show(notices: List<NewEpisodesNotice>) {
        if (notices.isEmpty() || !canNotify(NAME, "New episodes")) return
        // Replaces the one that is still there for the show.
        notices.forEach { notify(NAME, "$NAME-${it.showId}", it.title, it.text, createLink(it.opens)) }
    }

    /** Whether the user wants to see what [notify] sends to this channel, which exists afterwards. */
    private fun canNotify(
        channel: String,
        name: String,
    ): Boolean {
        val manager = NotificationManagerCompat.from(applicationContext)
        if (!manager.areNotificationsEnabled()) return false
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            applicationContext.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        manager.createNotificationChannel(
            NotificationChannelCompat.Builder(channel, NotificationManagerCompat.IMPORTANCE_DEFAULT).setName(name).build(),
        )
        return manager.getNotificationChannelCompat(channel)?.importance != NotificationManagerCompat.IMPORTANCE_NONE
    }

    /** @param tag another notification with it is replaced. */
    @SuppressLint("MissingPermission")
    private fun notify(
        channel: String,
        tag: String,
        title: String,
        text: String?,
        intent: Intent,
    ) {
        val notification = NotificationCompat
            .Builder(applicationContext, channel)
            .setSmallIcon(R.drawable.ic_new_episodes)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open(intent))
            .setAutoCancel(true)
            .build()
        NotificationManagerCompat.from(applicationContext).notify(tag, NOTIFICATION_ID, notification)
    }

    private fun createLink(id: MetadataId): Intent {
        val link = DeepLink(id, client.core.serverUrl?.takeIf { it.toServerAddress() != null })
        return createIntent(Intent.ACTION_VIEW, link.toUrl().toUri())
    }

    private fun createIntent(
        action: String,
        link: Uri? = null,
    ) = Intent(action, link, applicationContext, MainActivity::class.java)

    private fun open(intent: Intent): PendingIntent {
        return PendingIntent.getActivity(
            applicationContext,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }

    companion object {
        /** For news about requests that the user has seen in the app. */
        fun cancelRequestNews(context: Context) = NotificationManagerCompat.from(context).cancel(REQUESTS, NOTIFICATION_ID)

        /** For requests to join a household that the user has answered. */
        fun cancelHouseholdNews(context: Context) = NotificationManagerCompat.from(context).cancel(HOUSEHOLD, NOTIFICATION_ID)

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
