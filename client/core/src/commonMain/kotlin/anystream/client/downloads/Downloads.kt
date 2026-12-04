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
package anystream.client.downloads

import anystream.client.AnyStreamClient
import anystream.client.AnyStreamClientException
import anystream.client.PlaybackOrigin
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.api.DownloadCheck
import anystream.models.api.MAX_DOWNLOAD_ITEMS
import anystream.models.api.PlaybackProgress
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private const val RECORD_FILE = "record.json"
private const val PROGRESS_FILE = "progress.json"

/** For other apps and the system. */
private const val RESERVED_BYTES = 500L * 1024 * 1024

private val SAVE_INTERVAL = 5.seconds
private val SUBTITLE_RETRY_INTERVAL = 5.seconds
private const val MAX_SUBTITLE_REQUESTS = 60

/** While something is played, without a connection it isn't tried all the time. */
private val SEND_TIMEOUT = 5.seconds
private val SEND_RETRY_INTERVAL = 30.seconds

/** The position of another device is worth a moment, but not a long wait without a connection. */
private val REFRESH_TIMEOUT = 2.seconds

private val SAFE_NAME = "[A-Za-z0-9_-]+".toRegex()

/**
 * The original files that the current user keeps on this device. Everything is stored by the id of the user, and nobody
 * else sees or plays it. Only exists on platforms that can download.
 */
class Downloads(
    private val client: AnyStreamClient,
    private val files: DownloadFiles,
    private val transfers: DownloadTransfers,
    private val scope: CoroutineScope = client.core.scope,
    private val background: CoroutineDispatcher = Dispatchers.Default,
    private val clock: Clock = Clock.System,
    private val timeSource: TimeSource = TimeSource.Monotonic,
) {
    private data class Content(
        val userId: UserId,
        val records: Map<MediaLinkId, DownloadRecord>,
        val progress: OfflineProgress,
    ) {
        val hasUnsent: Boolean get() = progress.unsent.isNotEmpty() || records.values.any(DownloadRecord::hasUnsentTracks)
    }

    /** Of the current user, null until it was read. */
    private val content = MutableStateFlow<Content?>(null)

    /** Guards [content] and the files. */
    private val contentLock = Mutex()

    /** Everything that needs several steps. */
    private val taskLock = Mutex()

    private val origin = Origin()

    /** The newest is first. Null until it is known, and when nobody is signed in. */
    val items: StateFlow<List<DownloadItem>?> =
        combine(content, transfers.states) { content, states ->
            if (content == null || states == null) {
                null
            } else {
                content.records.values
                    .sortedByDescending(DownloadRecord::createdAt)
                    .map { it.toItem(content, states) }
            }
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    private val _positionsSent = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The server has received positions, so what it said before about titles is outdated. */
    val positionsSent: SharedFlow<Unit> = _positionsSent.asSharedFlow()

    val allowsMobileData: Flow<Boolean> get() = transfers.allowsMobileData

    init {
        scope.launch {
            client.user.user.map { it?.id }.distinctUntilChanged().collect { userId ->
                load(userId)
                if (userId != null) launch { syncOrRequest() }
            }
        }
    }

    fun setAllowsMobileData(isAllowed: Boolean) = transfers.setAllowsMobileData(isAllowed)

    suspend fun freeSpace(): Long = withContext(background) { transfers.freeSpace() }

    /** @throws DownloadException with a message for the user. */
    suspend fun start(
        mediaLinkId: MediaLinkId,
        title: DownloadTitle,
    ) = runTask {
        val userId = awaitContent()?.userId ?: throw DownloadException("Sign in to download.")
        startDownload(userId, mediaLinkId, title)
    }

    /** Continue after a failure, or replace the file by the one that the server has now. */
    suspend fun retry(mediaLinkId: MediaLinkId) =
        runTask {
            val content = awaitContent() ?: return@runTask
            val record = content.records[mediaLinkId] ?: return@runTask
            startDownload(content.userId, mediaLinkId, record.title)
        }

    /** What was played is still sent to the server. */
    suspend fun remove(mediaLinkId: MediaLinkId) =
        runTask {
            awaitContent()?.let { removeDownload(it.userId, mediaLinkId) }
        }

    /**
     * Before the user signs out, as nobody could remove the files later. Only what couldn't be sent stays.
     * It doesn't wait for other tasks, as they can wait for the server.
     */
    suspend fun removeAll() {
        val userId = client.user
            .authedUser()
            ?.id
            ?.takeIf { SAFE_NAME.matches(it.value) } ?: return
        if (awaitContent()?.hasUnsent == true) withTimeoutOrNull(SEND_TIMEOUT) { trySending(userId) { sendPlayed(userId) } }
        withContext(NonCancellable + background) {
            contentLock.withLock {
                val current = contentOf(userId)
                val unsent = (current?.progress ?: readProgress(userId)).onlyUnsent()
                files.delete(userId.value)
                if (unsent.entries.isNotEmpty()) writeProgress(userId, unsent)
                if (current != null) content.value = Content(userId, emptyMap(), unsent)
            }
            val states = withTimeoutOrNull(REFRESH_TIMEOUT) { transfers.states.filterNotNull().first() }
            states?.keys?.filter { it.userId == userId }?.forEach(transfers::remove)
        }
    }

    /**
     * Send what was played, and learn what changed on the server.
     *
     * @return false when something couldn't be sent because there is no connection.
     */
    suspend fun sync(): Boolean {
        val userId = awaitContent()?.userId ?: return true
        return trySending(userId) { syncNow(userId) }
    }

    /** @return false when there is no connection and something to send. */
    private suspend fun trySending(
        userId: UserId,
        send: suspend () -> Unit,
    ): Boolean =
        try {
            taskLock.withLock { send() }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            println("[downloads] failed to sync: $e")
            (e as? AnyStreamClientException)?.response != null || contentOf(userId)?.hasUnsent != true
        }

    /** When the app is opened. */
    fun syncLater() {
        scope.launch { syncOrRequest() }
    }

    private suspend fun syncOrRequest() {
        if (!sync()) transfers.requestSync()
    }

    /**
     * Play a file of this device, null when it isn't complete. Like a session of the server it ends when [scope] is
     * cancelled or the handle is closed.
     */
    fun playbackSession(
        scope: CoroutineScope,
        mediaLinkId: MediaLinkId,
        choice: TrackChoice?,
    ): PlaybackSessionHandle? {
        val userId = client.user.authedUser()?.id
        val content = content.value?.takeIf { it.userId == userId } ?: return null
        val record = content.records[mediaLinkId] ?: return null
        val key = record.keyOf(content.userId)
        if (transfers.states.value
                ?.get(key)
                ?.status != DownloadStatus.Complete
        ) {
            return null
        }

        val initialState = CompletableDeferred<PlaybackState>()
        val source = CompletableDeferred<PlaybackSource>()
        val failure = MutableStateFlow<PlaybackSessionException?>(null)
        val latestPosition = MutableStateFlow<Duration?>(null)
        val closeRequested = CompletableDeferred<Unit>()
        // Outlives the scope so that the last position is stored.
        val job = this.scope.launch {
            launch {
                closeRequested.await()
                initialState.cancel()
                source.cancel()
            }
            try {
                withTimeoutOrNull(REFRESH_TIMEOUT) { sync() }
                if (choice != null) saveTracks(content.userId, mediaLinkId, choice)
                val position = contentOf(content.userId)?.progress?.positionOf(mediaLinkId) ?: ZERO
                initialState.complete(record.toPlaybackState(content.userId, position))
                source.complete(createSource(key, record, choice))
                record(content.userId, record, position, latestPosition, closeRequested)
                syncOrRequest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = PlaybackSessionException("The download can't be read", e)
                failure.value = error
                initialState.completeExceptionally(error)
                source.completeExceptionally(error)
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                job.join()
            } finally {
                closeRequested.complete(Unit)
            }
        }
        return PlaybackSessionHandle(
            initialPlaybackState = initialState,
            source = source,
            failure = failure,
            latestPosition = latestPosition,
            // Nobody is told about it.
            isPaused = MutableStateFlow(null),
            closeRequested = closeRequested,
            origin = origin,
        )
    }

    private suspend fun record(
        userId: UserId,
        record: DownloadRecord,
        startPosition: Duration,
        latestPosition: StateFlow<Duration?>,
        closeRequested: CompletableDeferred<Unit>,
    ) = coroutineScope {
        val mediaLinkId = record.mediaLinkId
        val recorder = OfflineRecorder(
            mediaLinkId = mediaLinkId,
            runtime = record.info.runtime,
            position = startPosition,
            current = contentOf(userId)?.progress?.findContinuable(mediaLinkId, clock.now()),
            clock = clock,
            timeSource = timeSource,
        )
        val played = MutableStateFlow<PlaybackProgress?>(null)
        val updates = launch { latestPosition.filterNotNull().collect { played.value = recorder.update(it) } }
        val saved = MutableStateFlow<PlaybackProgress?>(null)
        val saving = launch {
            while (true) {
                played.first { it != saved.value }
                delay(SAVE_INTERVAL)
                saved.value = played.value?.also { saveProgress(userId, it) }
            }
        }
        // The user can go on with another device while this player is still open.
        val sending = launch {
            var isSyncRequested = false
            saved.filterNotNull().collect {
                if (withTimeoutOrNull(SEND_TIMEOUT) { trySending(userId) { sendPlayed(userId) } } == true) return@collect
                // The system can end the app before the player is closed.
                if (!isSyncRequested) transfers.requestSync()
                isSyncRequested = true
                delay(SEND_RETRY_INTERVAL)
            }
        }
        closeRequested.await()
        updates.cancelAndJoin()
        saving.cancelAndJoin()
        sending.cancelAndJoin()
        latestPosition.value?.let(recorder::update)?.let { saveProgress(userId, it) }
    }

    /**
     * Use [choice] the next time, too. Like on the server it counts for the whole title, so its other downloads start with
     * similar tracks.
     */
    private suspend fun saveTracks(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        choice: TrackChoice,
    ) {
        try {
            change(userId) { content ->
                val played = content.records[mediaLinkId]
                if (played == null || played.tracks.with(choice) == played.tracks) return@change content
                val changed = content.records.values.filter { it.title.rootId == played.title.rootId }.map { record ->
                    val isPlayed = record.mediaLinkId == mediaLinkId
                    val tracks = if (isPlayed) choice else choice.findSimilar(played.info.source, record.info.source)
                    // Only the latest choice is sent.
                    record.copy(tracks = record.tracks.with(tracks), hasUnsentTracks = isPlayed)
                }
                changed.forEach { writeRecord(userId, it) }
                content.copy(records = content.records + changed.associateBy(DownloadRecord::mediaLinkId))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("[downloads] failed to remember the tracks: $e")
        }
    }

    /** Also when another user has signed in while it was played. */
    private suspend fun saveProgress(
        userId: UserId,
        progress: PlaybackProgress,
    ) {
        try {
            if (change(userId) { it.copy(progress = it.progress.with(progress)) }) return
            withContext(NonCancellable + background) {
                contentLock.withLock {
                    // It is read again when the user is back.
                    if (contentOf(userId) == null) writeProgress(userId, readProgress(userId).with(progress))
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            println("[downloads] failed to save the position: $e")
        }
    }

    private suspend fun startDownload(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        title: DownloadTitle,
    ) {
        require(SAFE_NAME.matches(userId.value) && SAFE_NAME.matches(mediaLinkId.value)) { "Not a file name: $mediaLinkId" }
        val info = try {
            client.downloads.getInfo(userId, mediaLinkId, transfers.capabilities())
        } catch (e: AnyStreamClientException) {
            throw DownloadException(
                when (e.response?.status) {
                    null -> "Check your connection and try again."
                    HttpStatusCode.UnprocessableEntity -> "This device can't play the original file."
                    HttpStatusCode.NotFound -> "The server doesn't have the file."
                    else -> "The server refused the download."
                },
            )
        }
        val states = transfers.states.filterNotNull().first()
        val key = DownloadKey(userId, mediaLinkId, info.version)
        val existing = contentOf(userId)?.records?.get(mediaLinkId)
        // Others that continue on their own were promised space, too. The old version is only gone once the new one can start.
        val missing = contentOf(userId)
            ?.records
            ?.values
            .orEmpty()
            .filter { it.mediaLinkId != mediaLinkId }
            .sumOf { record ->
                val state = states[record.keyOf(userId)]?.takeIf { it.status.continues && !record.isOutdated }
                if (state == null) 0 else record.info.size - state.receivedBytes
            }
        val replaced = existing?.keyOf(userId)?.takeIf { it != key }
        val available = transfers.freeSpace() + (replaced?.let { states[it]?.receivedBytes } ?: 0)
        if (available - missing - RESERVED_BYTES < info.size - (states[key]?.receivedBytes ?: 0)) {
            throw DownloadException("There is not enough free space on this device.")
        }
        if (existing != null && replaced != null) removeDownload(userId, mediaLinkId)
        // Tracks mean the same only in the same file.
        val same = existing?.takeIf { it.info.version == info.version }
        val record = DownloadRecord(
            mediaLinkId = mediaLinkId,
            title = title,
            info = info,
            createdAt = existing?.createdAt ?: clock.now(),
            tracks = same?.tracks ?: TrackChoice(),
            hasUnsentTracks = same?.hasUnsentTracks == true,
        )
        val isStored = change(userId, { writeRecord(userId, record) }) {
            it.copy(records = it.records + (mediaLinkId to record))
        }
        // Another user has signed in.
        if (!isStored) return
        if (states[key]?.status != DownloadStatus.Complete) transfers.start(key)
        loadSubtitlesLater(userId, record)
    }

    private suspend fun removeDownload(
        userId: UserId,
        mediaLinkId: MediaLinkId,
    ) {
        val record = contentOf(userId)?.records?.get(mediaLinkId) ?: return
        change(userId, { files.delete("$userId/$mediaLinkId") }) { it.copy(records = it.records - mediaLinkId) }
        transfers.remove(record.keyOf(userId))
    }

    /** Positions first, then the tracks. */
    private suspend fun sendPlayed(userId: UserId) {
        // It is read in the background when the app starts.
        withTimeoutOrNull(REFRESH_TIMEOUT) {
            client.core.serverUrlFlow
                .filterNotNull()
                .first()
        }
        while (true) {
            val entries = contentOf(userId)
                ?.progress
                ?.unsent
                .orEmpty()
                .take(MAX_DOWNLOAD_ITEMS)
            if (entries.isEmpty()) break
            client.downloads.sendProgress(userId, entries, clock)
            change(userId) { it.copy(progress = it.progress.markSent(entries, clock.now())) }
            _positionsSent.tryEmit(Unit)
        }
        val changedTracks = contentOf(userId)
            ?.records
            ?.values
            .orEmpty()
            .filter { it.hasUnsentTracks }
        changedTracks.forEach { record ->
            client.downloads.rememberTracks(userId, record.mediaLinkId, record.info.version, record.tracks)
            updateRecord(userId, record.mediaLinkId) { if (it.tracks == record.tracks) it.copy(hasUnsentTracks = false) else it }
        }
    }

    private suspend fun syncNow(userId: UserId) {
        sendPlayed(userId)
        val records = contentOf(userId)?.records.orEmpty()
        val checks = records.keys.chunked(MAX_DOWNLOAD_ITEMS).flatMap { client.downloads.check(userId, it) }.filter {
            it.mediaLinkId in
                records
        }
        change(userId) { it.copy(progress = it.progress.with(checks)) }
        checks.forEach { check -> applyCheck(userId, records.getValue(check.mediaLinkId), check) }

        // The app can have ended while something was removed.
        transfers.states.value
            .orEmpty()
            .keys
            .filter { it.userId == userId }
            .filter { key -> contentOf(userId)?.run { records[key.mediaLinkId]?.info?.version != key.version } == true }
            .forEach(transfers::remove)
    }

    private suspend fun applyCheck(
        userId: UserId,
        record: DownloadRecord,
        check: DownloadCheck,
    ) {
        if (!check.isAllowed) return removeDownload(userId, record.mediaLinkId)
        val isOutdated = check.version != null && check.version != record.info.version
        if (isOutdated != record.isOutdated) updateRecord(userId, record.mediaLinkId) { it.copy(isOutdated = isOutdated) }
        if (isOutdated || check.version == null) return
        val status = transfers.states.value
            ?.get(record.keyOf(userId))
            ?.status
        if (status is DownloadStatus.Failed && status.reason == DownloadStatus.Failed.Reason.OTHER) transfers.start(record.keyOf(userId))
        loadSubtitlesLater(userId, record)
    }

    /** The server can need minutes to read them. */
    private fun loadSubtitlesLater(
        userId: UserId,
        record: DownloadRecord,
    ) {
        scope.launch {
            try {
                loadSubtitles(userId, record)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // The next sync tries it again.
                println("[downloads] failed to load subtitles: $e")
            }
        }
    }

    private suspend fun loadSubtitles(
        userId: UserId,
        record: DownloadRecord,
    ) {
        val directory = pathOf(userId, record.mediaLinkId)
        val stored = withContext(background) { files.list(directory) }
        record.info.source.subtitleTracks.forEachIndexed { index, track ->
            val name = subtitleFile(index)
            if (track.url == null || name in stored) return@forEachIndexed
            repeat(MAX_SUBTITLE_REQUESTS) {
                if (!isCurrent(userId, record)) return
                val subtitles = client.downloads.getSubtitles(track)
                if (subtitles != null) {
                    contentLock.withLock {
                        if (isCurrent(userId, record)) {
                            withContext(background) { files.write("$directory/$name", json.encodeToString(subtitles)) }
                        }
                    }
                    return@forEachIndexed
                }
                delay(SUBTITLE_RETRY_INTERVAL)
            }
        }
    }

    private fun isCurrent(
        userId: UserId,
        record: DownloadRecord,
    ) = contentOf(userId)
        ?.records
        ?.get(record.mediaLinkId)
        ?.info
        ?.version == record.info.version

    private suspend fun createSource(
        key: DownloadKey,
        record: DownloadRecord,
        choice: TrackChoice?,
    ): PlaybackSource {
        val stored = withContext(background) { files.list(pathOf(key.userId, key.mediaLinkId)) }
        val source = record.info.source
        val subtitles = source.subtitleTracks
            .withIndex()
            .filter { (index, _) -> subtitleFile(index) in stored }
            .map { (index, track) -> track.copy(url = pathOf(key.userId, key.mediaLinkId, subtitleFile(index))) }
        val audioTrack = choice?.audioTrack ?: record.tracks.audioTrack ?: source.audioTrack
        val subtitleTrack = choice?.subtitleTrack ?: record.tracks.subtitleTrack ?: source.subtitleTrack
        return source.copy(
            url = transfers.urlOf(key),
            audioTrack = audioTrack,
            subtitleTracks = subtitles,
            subtitleTrack = subtitleTrack.takeIf { id -> subtitles.any { it.id == id } },
        )
    }

    private inner class Origin : PlaybackOrigin {
        /** The server can convert a file that this device can't play. */
        override suspend fun isReachable(source: PlaybackSource): Boolean {
            val record = content.value?.run { records.values.find { transfers.urlOf(it.keyOf(userId)) == source.url } } ?: return false
            return withTimeoutOrNull(REFRESH_TIMEOUT * 2) { client.downloads.isReachable(record.info) } ?: false
        }

        override suspend fun getSubtitles(
            track: SubtitleTrack,
            position: Duration,
        ): SubtitleCues = withContext(background) { json.decodeFromString(checkNotNull(files.read(checkNotNull(track.url)))) }

        override suspend fun rememberTracks(
            mediaLinkId: MediaLinkId,
            token: String,
            choice: TrackChoice,
        ) {
            val userId = content.value?.userId ?: return
            saveTracks(userId, mediaLinkId, choice)
        }
    }

    private suspend fun <T> runTask(block: suspend () -> T): T = withContext(NonCancellable) { taskLock.withLock { block() } }

    private suspend fun load(userId: UserId?) =
        contentLock.withLock {
            content.value = null
            transfers.setCurrentUser(userId)
            if (userId == null || !SAFE_NAME.matches(userId.value)) return@withLock
            content.value = withContext(background) {
                Content(
                    userId = userId,
                    records = files
                        .list(userId.value)
                        .mapNotNull { files.readJson<DownloadRecord>("$userId/$it/$RECORD_FILE") }
                        .associateBy { it.mediaLinkId },
                    progress = readProgress(userId),
                )
            }
        }

    private fun readProgress(userId: UserId) = files.readJson<OfflineProgress>("$userId/$PROGRESS_FILE") ?: OfflineProgress()

    private fun writeProgress(
        userId: UserId,
        progress: OfflineProgress,
    ) = files.write("$userId/$PROGRESS_FILE", json.encodeToString(progress))

    private inline fun <reified T> DownloadFiles.readJson(path: String): T? =
        try {
            read(path)?.let { json.decodeFromString<T>(it) }
        } catch (e: IllegalArgumentException) {
            println("[downloads] ignored $path: $e")
            null
        }

    private fun contentOf(userId: UserId): Content? = content.value?.takeIf { it.userId == userId }

    /** The content of the current user once it was read, null when nobody is signed in. */
    private suspend fun awaitContent(): Content? {
        val userId = client.user.authedUser()?.id ?: return null
        return withTimeoutOrNull(SAVE_INTERVAL) { content.filterNotNull().first { it.userId == userId } }
    }

    private suspend fun updateRecord(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        update: (DownloadRecord) -> DownloadRecord,
    ) {
        change(userId) { content ->
            val record = content.records[mediaLinkId]?.let(update) ?: return@change content
            writeRecord(userId, record)
            content.copy(records = content.records + (mediaLinkId to record))
        }
    }

    private fun writeRecord(
        userId: UserId,
        record: DownloadRecord,
    ) = files.write(pathOf(userId, record.mediaLinkId, RECORD_FILE), json.encodeToString(record))

    /** Does nothing and returns false when [userId] isn't the current user anymore. */
    private suspend fun change(
        userId: UserId,
        writeFiles: () -> Unit = {},
        update: (Content) -> Content,
    ): Boolean =
        withContext(NonCancellable + background) {
            contentLock.withLock {
                val current = content.value
                if (current?.userId != userId) return@withLock false
                writeFiles()
                val changed = update(current)
                if (changed.progress != current.progress) writeProgress(userId, changed.progress)
                content.value = changed
                true
            }
        }

    private fun DownloadRecord.toItem(
        content: Content,
        states: Map<DownloadKey, TransferState>,
    ): DownloadItem {
        // The app can have ended before the transfer was started.
        val state = states[keyOf(content.userId)] ?: TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER))
        val status = if (isOutdated && state.status != DownloadStatus.Complete) {
            DownloadStatus.Failed(DownloadStatus.Failed.Reason.REPLACED)
        } else {
            state.status
        }
        return DownloadItem(this, status, state.progress, content.progress.positionOf(mediaLinkId))
    }

    private fun DownloadRecord.toPlaybackState(
        userId: UserId,
        position: Duration,
    ) = PlaybackState(
        id = PlaybackStateId("offline"),
        mediaLinkId = mediaLinkId,
        metadataId = title.mediaId,
        userId = userId,
        position = position,
        runtime = info.runtime,
        createdAt = clock.now(),
        updatedAt = clock.now(),
    )

    private fun DownloadRecord.keyOf(userId: UserId) = DownloadKey(userId, mediaLinkId, info.version)

    private fun subtitleFile(index: Int) = "subtitles-$index.json"

    private fun pathOf(
        userId: UserId,
        mediaLinkId: MediaLinkId,
    ) = "$userId/$mediaLinkId"

    private fun pathOf(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        name: String,
    ) = "${pathOf(userId, mediaLinkId)}/$name"
}
