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

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.scheduler.Requirements
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import anystream.client.AnyStreamClient
import anystream.client.api.AnyStreamApiCore
import anystream.client.downloads.DownloadKey
import anystream.client.downloads.DownloadStatus
import anystream.client.downloads.DownloadStatus.Failed
import anystream.client.downloads.DownloadStatus.Waiting
import anystream.client.downloads.DownloadTransfers
import anystream.client.downloads.TransferState
import anystream.models.ClientCapabilities
import anystream.models.UserId
import anystream.ui.util.ActivityProvider
import anystream.ui.util.AndroidMobileData
import anystream.ui.video.findAppIntent
import anystream.ui.video.findMedia3Capabilities
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors

private const val TAG = "Downloads"
private const val URL_SCHEME = "anystream-download"
private const val CHANNEL_ID = "downloads"
private const val MOBILE_DATA_KEY = "ALLOWS_MOBILE_DATA"

/** With the default of 5 MB, a movie would have thousands of files. */
private const val FRAGMENT_BYTES = 64L * 1024 * 1024
private const val TIMEOUT_MS = 30_000
private const val RETRIES = 10
private const val PROGRESS_INTERVAL_MS = 1_000L
private const val WAKE_LOCK_MS = 60_000L
private const val STOPPED_FOR_OTHER_USER = 1

internal fun DownloadKey.toUri(): Uri =
    Uri
        .Builder()
        .scheme(URL_SCHEME)
        .authority("file")
        .appendPath(userId.value)
        .appendPath(mediaLinkId.value)
        .appendPath(version)
        .build()

internal fun Uri.toDownloadKey(): DownloadKey? =
    takeIf {
        scheme == URL_SCHEME
    }?.let { DownloadKey.parse(it.path.orEmpty().removePrefix("/")) }

/**
 * Downloads with Media3. Has to be created on the main thread, and exists once as it owns its directory.
 *
 * Nothing that is stored contains the address of the server or a session.
 */
@OptIn(UnstableApi::class)
class MediaTransfers(
    private val context: Context,
    private val client: AnyStreamClient,
    private val activityProvider: ActivityProvider,
    directory: File,
) : DownloadTransfers {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val directory = directory.apply { mkdirs() }
    private val mobileData = AndroidMobileData(context)
    private val preferences = context.getSharedPreferences("downloads", Context.MODE_PRIVATE)
    private val database = StandaloneDatabaseProvider(context)
    private val cache = SimpleCache(this.directory, NoOpCacheEvictor(), database)
    private val executor = Executors.newSingleThreadExecutor()
    private val wakeLock = context
        .getSystemService(PowerManager::class.java)
        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "anystream:downloads")
        .apply { setReferenceCounted(false) }

    private val downloadIndex = DefaultDownloadIndex(database)
    internal val manager = DownloadManager(
        context,
        downloadIndex,
        DefaultDownloaderFactory(
            CacheDataSource
                .Factory()
                .setCache(cache)
                .setCacheWriteDataSinkFactory(CacheDataSink.Factory().setCache(cache).setFragmentSize(FRAGMENT_BYTES))
                .setUpstreamDataSourceFactory(
                    ResolvingDataSource.Factory(
                        DefaultHttpDataSource.Factory().setConnectTimeoutMs(TIMEOUT_MS).setReadTimeoutMs(TIMEOUT_MS),
                        ::authorize,
                    ),
                ),
            executor,
        ),
    )

    private val _states = MutableStateFlow<Map<DownloadKey, TransferState>?>(null)
    override val states: StateFlow<Map<DownloadKey, TransferState>?> = _states.asStateFlow()

    private val _allowsMobileData = MutableStateFlow(preferences.getBoolean(MOBILE_DATA_KEY, false))
    override val allowsMobileData: StateFlow<Boolean> = _allowsMobileData.asStateFlow()

    override val capabilities: suspend () -> ClientCapabilities = { findMedia3Capabilities(context) }

    /** The rest is only used on the main thread. */
    private val failures = mutableMapOf<DownloadKey, Failed.Reason>()
    private var currentUser: UserId? = null
    private var isUserKnown = false
    private var progressJob: Job? = null
    private var keepsEpisodes = false

    /** Whether [hasWork] is known in a new process. */
    internal val isReady: Boolean get() = states.value != null && (isUserKnown || client.user.authedUser() == null)

    /** Whether the user can still download something. */
    internal val hasWork: Boolean
        get() = states.value.orEmpty().any { (key, state) ->
            key.userId == currentUser && (state.status is Waiting || state.status == DownloadStatus.Running)
        }

    /** Then only the user can help. */
    internal val lacksSpace: Boolean get() = manager.notMetRequirements and Requirements.DEVICE_STORAGE_NOT_LOW != 0

    init {
        manager.maxParallelDownloads = 1
        manager.minRetryCount = RETRIES
        manager.requirements = createRequirements()
        manager.addListener(Listener())
        scope.launch {
            val stored = withContext(Dispatchers.IO) {
                downloadIndex.getDownloads().use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.download) } }
            }
            // What changed meanwhile is newer, and what was removed is not in the way of anything.
            _states.update { current -> stored.mapNotNull(::describe).toMap() + current.orEmpty() }
            stopOtherUsers()
            run()
        }
    }

    private inner class Listener : DownloadManager.Listener {
        override fun onDownloadChanged(
            downloadManager: DownloadManager,
            download: Download,
            finalException: Exception?,
        ) {
            val key = DownloadKey.parse(download.request.id) ?: return
            if (finalException != null) {
                Log.w(TAG, "Failed to download ${key.mediaLinkId}", finalException)
                failures[key] = finalException.toReason()
            }
            val state = describe(download)?.second
            _states.update { states -> states?.let { if (state == null) it - key else it + (key to state) } }
            if (download.state == Download.STATE_DOWNLOADING) reportProgress()
        }

        override fun onDownloadRemoved(
            downloadManager: DownloadManager,
            download: Download,
        ) {
            DownloadKey.parse(download.request.id)?.let { key -> _states.update { it?.minus(key) } }
        }

        override fun onRequirementsStateChanged(
            downloadManager: DownloadManager,
            requirements: Requirements,
            notMetRequirements: Int,
        ) = updateCurrent()
    }

    override fun setAllowsMobileData(isAllowed: Boolean) {
        preferences.edit { putBoolean(MOBILE_DATA_KEY, isAllowed) }
        _allowsMobileData.value = isAllowed
        scope.launch {
            manager.requirements = createRequirements()
            run(isChanged = true)
            if (keepsEpisodes) KeepEpisodesJobService.schedule(context, isAllowed)
        }
    }

    override fun start(key: DownloadKey) {
        _states.update { it.orEmpty() + (key to TransferState(Waiting(Waiting.Reason.QUEUE), progress = it?.get(key)?.progress ?: 0f)) }
        scope.launch {
            val request = DownloadRequest.Builder(key.toString(), key.toUri()).setCustomCacheKey(key.toString()).build()
            manager.addDownload(request, if (key.userId == currentUser) Download.STOP_REASON_NONE else STOPPED_FOR_OTHER_USER)
            requestNotifications()
            run()
        }
    }

    override fun remove(key: DownloadKey) {
        _states.update { it?.minus(key) }
        scope.launch { manager.removeDownload(key.toString()) }
    }

    /** The caches of other apps aren't counted, they would have to be cleared first. */
    @SuppressLint("UsableSpace")
    override fun freeSpace(): Long = directory.usableSpace

    override fun canLoadPictures(): Boolean = allowsMobileData.value || !mobileData.isActive()

    override fun setCurrentUser(userId: UserId?) {
        scope.launch {
            currentUser = userId
            isUserKnown = true
            stopOtherUsers()
            run()
        }
    }

    private fun stopOtherUsers() {
        states.value.orEmpty().filterValues { it.status != DownloadStatus.Complete }.keys.forEach { key ->
            val reason = if (key.userId == currentUser) Download.STOP_REASON_NONE else STOPPED_FOR_OTHER_USER
            manager.setStopReason(key.toString(), reason)
        }
    }

    override fun requestSync() = SyncJobService.schedule(context)

    override fun setKeepsEpisodes(isKeeping: Boolean) {
        scope.launch {
            keepsEpisodes = isKeeping
            if (isKeeping) KeepEpisodesJobService.schedule(context, allowsMobileData.value) else KeepEpisodesJobService.cancel(context)
        }
    }

    override fun urlOf(key: DownloadKey): String = key.toUri().toString()

    /**
     * Continue in the background. The system only allows it while the app is visible, otherwise this is called again then.
     *
     * @param isChanged a job that is running has other requirements now.
     */
    internal fun run(isChanged: Boolean = false) {
        if (!hasWork) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            TransferJobService.schedule(context, allowsMobileData.value, isChanged)
        } else {
            TransferService.start(context)
        }
    }

    /** The system may have ended what was running. */
    fun onAppVisible() = run()

    /** Null when [url] isn't a download. Never asks the server. */
    fun createMediaSource(
        url: String,
        mediaItem: MediaItem,
    ): MediaSource? {
        val key = Uri.parse(url).toDownloadKey() ?: return null
        val offline = CacheDataSource
            .Factory()
            .setCache(cache)
            .setCacheWriteDataSinkFactory(null)
        return ProgressiveMediaSource.Factory(offline).createMediaSource(mediaItem.buildUpon().setCustomCacheKey(key.toString()).build())
    }

    internal fun createNotification(
        downloads: List<Download> = manager.currentDownloads,
        notMetRequirements: Int = manager.notMetRequirements,
    ): Notification {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, "Saving to this device", NotificationManager.IMPORTANCE_LOW)
            context.getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
        val running = downloads.filter { it.state == Download.STATE_DOWNLOADING }
        val isRunning = running.isNotEmpty()
        // It is below zero until the size is known.
        val percent = running
            .map(Download::getPercentDownloaded)
            .filter { it >= 0 }
            .average()
            .takeUnless(Double::isNaN)
        return NotificationCompat
            .Builder(context, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(if (isRunning) "Saving to this device" else findWaitingReason(notMetRequirements).notificationTitle)
            .setContentIntent(findAppIntent(context))
            .setProgress(if (isRunning) 100 else 0, percent?.toInt() ?: 0, isRunning && percent == null)
            .setOngoing(true)
            .setShowWhen(false)
            .build()
    }

    /** Called for every request, as the session and the address can change while something is downloaded. */
    private fun authorize(spec: DataSpec): DataSpec {
        val key = checkNotNull(spec.uri.toDownloadKey())

        fun checkUser() {
            if (client.user.authedUser()?.id != key.userId) throw IOException("The user is signed out")
        }
        checkUser()
        val token = client.user.token ?: throw IOException("The user is signed out")
        // Otherwise it can be the token of the next one.
        checkUser()
        val server = client.core.serverUrl ?: throw IOException("The server isn't known yet")
        val url = Uri
            .parse(server)
            .buildUpon()
            .appendEncodedPath("api/downloads")
            .appendPath(key.mediaLinkId.value)
            .appendPath("file")
            .appendQueryParameter("version", key.version)
            .build()
        return spec
            .buildUpon()
            .setUri(url)
            .setHttpRequestHeaders(spec.httpRequestHeaders + (AnyStreamApiCore.SESSION_KEY to token))
            .build()
    }

    private fun createRequirements() =
        Requirements(
            (if (allowsMobileData.value) Requirements.NETWORK else Requirements.NETWORK_UNMETERED) or Requirements.DEVICE_STORAGE_NOT_LOW,
        )

    /** The manager only reports when the state changes. */
    private fun reportProgress() {
        if (progressJob?.isActive == true) return
        progressJob = scope.launch {
            while (isActive && manager.currentDownloads.any { it.state == Download.STATE_DOWNLOADING }) {
                wakeLock.acquire(WAKE_LOCK_MS)
                updateCurrent()
                delay(PROGRESS_INTERVAL_MS)
            }
            wakeLock.release()
        }
    }

    private fun updateCurrent() {
        val current = manager.currentDownloads.mapNotNull(::describe)
        // Those that are being removed are gone already.
        _states.update { states -> states?.let { it + current.filter { (key) -> key in it } } }
    }

    /** Null while it is removed. */
    private fun describe(download: Download): Pair<DownloadKey, TransferState>? {
        val key = DownloadKey.parse(download.request.id) ?: return null
        val status = when (download.state) {
            Download.STATE_COMPLETED -> DownloadStatus.Complete
            Download.STATE_DOWNLOADING -> DownloadStatus.Running
            Download.STATE_FAILED -> Failed(failures[key] ?: Failed.Reason.OTHER)
            Download.STATE_REMOVING -> return null
            else -> Waiting(findWaitingReason(manager.notMetRequirements))
        }
        val progress = if (download.contentLength > 0) download.bytesDownloaded.toFloat() / download.contentLength else 0f
        return key to TransferState(status, progress.coerceIn(0f, 1f), download.bytesDownloaded)
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val activity = activityProvider.activity ?: return
        val permission = Manifest.permission.POST_NOTIFICATIONS
        // Downloads work without it, so the system decides how often it asks.
        if (ContextCompat.checkSelfPermission(activity, permission) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(activity, arrayOf(permission), 0)
        }
    }
}

@OptIn(UnstableApi::class)
internal fun findWaitingReason(notMetRequirements: Int): Waiting.Reason =
    when {
        notMetRequirements and Requirements.DEVICE_STORAGE_NOT_LOW != 0 -> Waiting.Reason.SPACE
        notMetRequirements and Requirements.NETWORK_UNMETERED != 0 -> Waiting.Reason.WIFI
        notMetRequirements and Requirements.NETWORK != 0 -> Waiting.Reason.NETWORK
        else -> Waiting.Reason.QUEUE
    }

internal val Waiting.Reason.notificationTitle: String
    get() = when (this) {
        Waiting.Reason.QUEUE -> "Saving to this device"
        Waiting.Reason.NETWORK -> "Waiting for a connection"
        Waiting.Reason.WIFI -> "Waiting for Wi-Fi"
        Waiting.Reason.SPACE -> "Waiting for free space"
    }

internal fun Throwable.toReason(): Failed.Reason {
    val causes = generateSequence(this) { it.cause }.take(10).toList()
    val responseCode = causes.firstNotNullOfOrNull { (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
    return when {
        responseCode == 409 -> Failed.Reason.REPLACED
        responseCode == 404 -> Failed.Reason.MISSING
        causes.any { it is ErrnoException && it.errno == OsConstants.ENOSPC } -> Failed.Reason.SPACE
        else -> Failed.Reason.OTHER
    }
}
