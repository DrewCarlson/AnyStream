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
package anystream.ui.downloads

import android.app.Notification
import android.app.Service
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Scheduler
import anystream.di.AndroidAppGraph
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val TAG = "Downloads"
private const val NOTIFICATION_ID = 2001
private const val TRANSFER_JOB_ID = 2001
private const val SYNC_JOB_ID = 2002
private const val NOTIFICATION_INTERVAL_MS = 2_000L

/** Has to be the application, as the system creates the services. */
interface AppGraphOwner {
    val appGraph: AndroidAppGraph
}

private val Service.appGraph: AndroidAppGraph get() = (application as AppGraphOwner).appGraph

/** Together with what tells it who is signed in. Null on televisions. */
@get:OptIn(UnstableApi::class)
private val Service.transfers: MediaTransfers? get() = appGraph.downloads?.let { appGraph.mediaTransfers }

/**
 * Downloads until all is done, however long it takes. The system waits for the network, also when the app isn't used, and
 * a foreground service would only get some hours a day.
 */
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
@OptIn(UnstableApi::class)
class TransferJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val transfers = transfers ?: return false
        isRunning = true

        fun showNotification() =
            setNotification(params, NOTIFICATION_ID, transfers.createNotification(), JOB_END_NOTIFICATION_POLICY_REMOVE)
        showNotification()
        transfers.manager.resumeDownloads()
        job = scope.launch {
            while (!transfers.isReady || (transfers.hasWork && !transfers.lacksSpace)) {
                delay(NOTIFICATION_INTERVAL_MS)
                showNotification()
            }
            isRunning = false
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        isRunning = false
        val transfers = transfers ?: return false
        transfers.manager.pauseDownloads()
        return transfers.hasWork
    }

    companion object {
        private var isRunning = false

        /** @param isChanged replaces a job that is running. */
        fun schedule(
            context: Context,
            allowsMobileData: Boolean,
            isChanged: Boolean,
        ) {
            if (isRunning && !isChanged) return
            val job = JobInfo
                .Builder(TRANSFER_JOB_ID, ComponentName(context, TransferJobService::class.java))
                .setUserInitiated(true)
                .setRequiredNetworkType(if (allowsMobileData) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED)
                .setEstimatedNetworkBytes(JobInfo.NETWORK_BYTES_UNKNOWN.toLong(), JobInfo.NETWORK_BYTES_UNKNOWN.toLong())
                .build()
            val result = context.getSystemService(JobScheduler::class.java).schedule(job)
            if (result != JobScheduler.RESULT_SUCCESS) Log.i(TAG, "Downloads continue when the app is visible")
        }
    }
}

/** For systems without [TransferJobService]. */
@OptIn(UnstableApi::class)
class TransferService : DownloadService(NOTIFICATION_ID) {
    override fun getDownloadManager(): DownloadManager = checkNotNull(transfers).manager

    /** It would start this service in the background, where newer systems don't allow it. So this one waits for the network. */
    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(
        downloads: List<Download>,
        notMetRequirements: Int,
    ): Notification = checkNotNull(transfers).createNotification(downloads, notMetRequirements)

    companion object {
        fun start(context: Context) {
            try {
                startForeground(context, TransferService::class.java)
            } catch (e: IllegalStateException) {
                Log.i(TAG, "Downloads continue when the app is visible", e)
            }
        }
    }
}

/** Sends what was played without a connection. */
class SyncJobService : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val downloads = appGraph.downloads ?: return false
        job = scope.launch { jobFinished(params, !downloads.sync()) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        job?.cancel()
        return true
    }

    companion object {
        fun schedule(context: Context) {
            val job = JobInfo
                .Builder(SYNC_JOB_ID, ComponentName(context, SyncJobService::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                .build()
            context.getSystemService(JobScheduler::class.java).schedule(job)
        }
    }
}
