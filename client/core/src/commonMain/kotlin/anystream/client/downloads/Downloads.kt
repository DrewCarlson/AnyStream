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
import anystream.models.MetadataId
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.VideoQuality
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadInfo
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
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

private const val RECORD_FILE = "record.json"
private const val PROGRESS_FILE = "progress.json"
private const val SETTINGS_FILE = "settings.json"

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

/** How often to ask for a file that the server converts, only while the app runs. */
private val ORDER_INTERVAL = 5.seconds
private val ORDER_RETRY_INTERVAL = 30.seconds

private val SAFE_NAME = "[A-Za-z0-9_-]+".toRegex()

/**
 * The files that the current user keeps on this device. Everything is stored by the id of the user, and nobody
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
        val settings: DownloadSettings,
    ) {
        val hasUnsent: Boolean get() = progress.unsent.isNotEmpty() || records.values.any(DownloadRecord::hasUnsentTracks)
    }

    /** What has to be done next for a file that the server converts. */
    private enum class OrderStep { ASK, START, ORDER_AGAIN, RELEASE }

    /** Of the current user, null until it was read. */
    private val content = MutableStateFlow<Content?>(null)

    /** Guards [content] and the files. */
    private val contentLock = Mutex()

    /** Everything that needs several steps. */
    private val taskLock = Mutex()

    private val origin = Origin()

    /** They are not removed meanwhile, except by the user. */
    private val playing = MutableStateFlow<Set<MediaLinkId>>(emptySet())

    /** See [inListOrder]. Null until it is known, and when nobody is signed in. */
    val items: StateFlow<List<DownloadItem>?> =
        combine(content, transfers.states) { content, states ->
            if (content == null || states == null) {
                null
            } else {
                content.records.values
                    .inListOrder()
                    .map { it.toItem(content, states) }
            }
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    private val _positionsSent = MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** The server has received positions, so what it said before about titles is outdated. */
    val positionsSent: SharedFlow<Unit> = _positionsSent.asSharedFlow()

    val allowsMobileData: Flow<Boolean> get() = transfers.allowsMobileData

    /** What the user wants at most, null for the original. */
    val quality: Flow<VideoQuality?> get() = content.map { it?.settings?.quality }.distinctUntilChanged()

    /** Shows whose next episodes are always on this device. */
    val keptShows: Flow<List<KeptShow>> get() = content.map { it?.settings?.shows.orEmpty() }.distinctUntilChanged()

    init {
        scope.launch {
            combine(content, transfers.states) { content, states -> content?.userId to content?.findOrders(states).orEmpty() }
                .distinctUntilChanged()
                .collectLatest { (userId, orders) ->
                    if (userId == null || orders.isEmpty()) return@collectLatest
                    while (true) {
                        val isDone = runTask { followOrders(userId) }
                        delay(if (isDone) ORDER_INTERVAL else ORDER_RETRY_INTERVAL)
                    }
                }
        }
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
        val content = awaitContent() ?: throw DownloadException("Sign in to download.")
        startDownload(content.userId, mediaLinkId, title, content.settings.quality)
    }

    /** For downloads that are started later. */
    suspend fun setQuality(quality: VideoQuality?) {
        val userId = awaitContent()?.userId ?: return
        change(userId) { it.copy(settings = it.settings.copy(quality = quality)) }
    }

    /**
     * Always have the next [count] files of a show that weren't watched, and remove those that were.
     *
     * @param count 0 to stop, what is on the device stays then.
     * @throws DownloadException with a message for the user when they can't be downloaded now. They are tried again later.
     */
    suspend fun keepEpisodes(
        showId: MetadataId,
        name: String,
        count: Int,
    ) = runTask {
        val userId = awaitContent()?.userId ?: throw DownloadException("Sign in to download.")
        val show = KeptShow(showId, name, count).takeIf { count > 0 }
        change(userId) { content ->
            val freed = if (show == null) content.records.values.filter { it.keptFor == showId } else emptyList()
            val records = freed.map { it.copy(keptFor = null) }
            records.forEach { writeRecord(userId, it) }
            content.copy(
                records = content.records + records.associateBy(DownloadRecord::mediaLinkId),
                settings = content.settings.copy(shows = content.settings.shows.filterNot { it.id == showId } + listOfNotNull(show)),
            )
        }
        transfers.setKeepsEpisodes(
            contentOf(userId)
                ?.settings
                ?.shows
                .orEmpty()
                .isNotEmpty(),
        )
        if (show == null) return@runTask
        try {
            keepEpisodes(userId, show)
        } catch (_: AnyStreamClientException) {
            throw DownloadException("The episodes are downloaded once the server can be reached.")
        }
    }

    /** Continue after a failure, or replace the file by the one that the server has now. */
    suspend fun retry(mediaLinkId: MediaLinkId) =
        runTask {
            val content = awaitContent() ?: return@runTask
            val record = content.records[mediaLinkId] ?: return@runTask
            startDownload(content.userId, mediaLinkId, record.title, record.quality, record.keptFor)
        }

    /** What was played is still sent to the server. */
    suspend fun remove(mediaLinkId: MediaLinkId) =
        runTask {
            val content = awaitContent() ?: return@runTask
            content.records[mediaLinkId]?.keptFor?.let { showId ->
                change(content.userId) { it.copy(settings = it.settings.withoutFile(showId, mediaLinkId)) }
            }
            removeDownload(content.userId, mediaLinkId)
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
        withTimeoutOrNull(REFRESH_TIMEOUT) { contentOf(userId)?.records?.values?.forEach { release(it) } }
        withContext(NonCancellable + background) {
            contentLock.withLock {
                val current = contentOf(userId)
                val unsent = (current?.progress ?: readProgress(userId)).onlyUnsent()
                files.delete(userId.value)
                if (unsent.entries.isNotEmpty()) writeProgress(userId, unsent)
                if (current != null) content.value = Content(userId, emptyMap(), unsent, DownloadSettings())
            }
            transfers.setKeepsEpisodes(false)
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
            playing.update { it + mediaLinkId }
            launch {
                closeRequested.await()
                initialState.cancel()
                source.cancel()
            }
            try {
                withTimeoutOrNull(REFRESH_TIMEOUT) { trySending(content.userId) { checkFiles(content.userId) } }
                if (choice != null) saveTracks(content.userId, mediaLinkId, choice)
                val latest = contentOf(content.userId)?.progress?.findLatest(mediaLinkId)
                val position = latest?.position ?: ZERO
                initialState.complete(record.toPlaybackState(content.userId, position, latest?.updatedAt ?: clock.now()))
                source.complete(createSource(key, record, choice))
                record(content.userId, record, position, latestPosition, closeRequested)
                playing.update { it - mediaLinkId }
                syncOrRequest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = PlaybackSessionException("The download can't be read", e)
                failure.value = error
                initialState.completeExceptionally(error)
                source.completeExceptionally(error)
            } finally {
                playing.update { it - mediaLinkId }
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
        quality: VideoQuality?,
        keptFor: MetadataId? = null,
    ) {
        require(SAFE_NAME.matches(userId.value) && SAFE_NAME.matches(mediaLinkId.value)) { "Not a file name: $mediaLinkId" }
        val existing = contentOf(userId)?.records?.get(mediaLinkId)
        val order = existing?.order ?: Random.nextBytes(16).toHexString()
        val info = try {
            client.downloads.getInfo(userId, mediaLinkId, transfers.capabilities(), quality, order)
        } catch (e: AnyStreamClientException) {
            throw DownloadException(
                when (e.response?.status) {
                    null -> "Check your connection and try again."
                    HttpStatusCode.UnprocessableEntity -> "This device can't play the file, and the server can't convert it for you."
                    HttpStatusCode.NotFound -> "The server doesn't have the file."
                    HttpStatusCode.TooManyRequests -> "The server already converts many files for you. Try again later."
                    else -> "The server refused the download."
                },
            )
        }
        val states = transfers.states.filterNotNull().first()
        val key = DownloadKey(userId, mediaLinkId, info.version)
        // Others that continue on their own were promised space, too. The old version is only gone once the new one can start.
        val missing = contentOf(userId)
            ?.records
            ?.values
            .orEmpty()
            .filter { it.mediaLinkId != mediaLinkId }
            .sumOf { record ->
                val state = record.stateOf(userId, states)
                if (state.status.continues) record.info.size - state.receivedBytes else 0
            }
        val replaced = existing?.keyOf(userId)?.takeIf { it != key }
        val available = transfers.freeSpace() + (replaced?.let { states[it]?.receivedBytes } ?: 0)
        if (available - missing - RESERVED_BYTES < info.size - (states[key]?.receivedBytes ?: 0)) {
            throw DownloadException("There is not enough free space on this device.")
        }
        if (existing != null && replaced != null) deleteFiles(userId, existing)
        // Tracks mean the same only in the same file.
        val same = existing?.takeIf { it.info.originalVersion == info.originalVersion }
        val record = DownloadRecord(
            mediaLinkId = mediaLinkId,
            title = title,
            info = info,
            createdAt = existing?.createdAt ?: clock.now(),
            tracks = same?.tracks ?: TrackChoice(),
            hasUnsentTracks = same?.hasUnsentTracks == true,
            quality = quality,
            order = order.takeIf { info.conversion != null },
            keptFor = keptFor,
        )
        val isStored = change(userId, { writeRecord(userId, record) }) {
            it.copy(records = it.records + (mediaLinkId to record))
        }
        // Another user has signed in.
        if (!isStored) return
        val isReady = info.conversion?.run { state == DownloadConversion.State.READY } ?: true
        if (isReady && states[key]?.status != DownloadStatus.Complete) transfers.start(key)
        loadSubtitlesLater(userId, record)
    }

    private suspend fun removeDownload(
        userId: UserId,
        mediaLinkId: MediaLinkId,
    ) {
        val record = contentOf(userId)?.records?.get(mediaLinkId) ?: return
        deleteFiles(userId, record)
        scope.launch { release(record) }
    }

    private suspend fun deleteFiles(
        userId: UserId,
        record: DownloadRecord,
    ) {
        change(userId, { files.delete(pathOf(userId, record.mediaLinkId)) }) { it.copy(records = it.records - record.mediaLinkId) }
        transfers.remove(record.keyOf(userId))
    }

    /** The server deletes what nobody asks for after some days, too. */
    private suspend fun release(record: DownloadRecord): Boolean {
        val order = record.order ?: return true
        return attempt("release a converted file") { client.downloads.deleteOrder(record.mediaLinkId, order) }
    }

    private suspend fun attempt(
        name: String,
        block: suspend () -> Unit,
    ): Boolean =
        try {
            block()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            println("[downloads] failed to $name: $e")
            false
        }

    private fun Content.findOrders(states: Map<DownloadKey, TransferState>?): Map<MediaLinkId, OrderStep> {
        if (states == null) return emptyMap()
        return records.values
            .mapNotNull { record -> record.findStep(states[record.keyOf(userId)]?.status)?.let { record.mediaLinkId to it } }
            .toMap()
    }

    private fun DownloadRecord.findStep(transfer: DownloadStatus?): OrderStep? {
        val conversion = info.conversion ?: return null
        return when {
            transfer == DownloadStatus.Complete -> OrderStep.RELEASE

            isOutdated || conversion.state == DownloadConversion.State.FAILED -> null

            // The server deletes files that weren't downloaded for days, and never replaces them.
            transfer == DownloadStatus.Failed(DownloadStatus.Failed.Reason.REPLACED) -> OrderStep.ORDER_AGAIN

            conversion.state != DownloadConversion.State.READY -> OrderStep.ASK

            transfer == null -> OrderStep.START

            else -> null
        }
    }

    /** Download what the server has converted. @return false when something has to be tried again. */
    private suspend fun followOrders(userId: UserId): Boolean {
        val content = contentOf(userId) ?: return true
        return content
            .findOrders(transfers.states.value)
            .map { (id, step) ->
                attempt("follow a conversion") { proceed(userId, content.records.getValue(id), step) }
            }.all { it }
    }

    private suspend fun proceed(
        userId: UserId,
        record: DownloadRecord,
        step: OrderStep,
    ) {
        when (step) {
            OrderStep.ASK -> {
                val conversion = client.downloads.getOrder(record.mediaLinkId, checkNotNull(record.order))
                    ?: return proceed(userId, record, OrderStep.ORDER_AGAIN)
                updateRecord(userId, record.mediaLinkId) { it.copy(info = it.info.with(conversion)) }
                if (conversion.state == DownloadConversion.State.READY) proceed(userId, record, OrderStep.START)
            }

            OrderStep.START -> {
                if (contentOf(userId)
                        ?.records
                        ?.get(record.mediaLinkId)
                        ?.info
                        ?.version == record.info.version
                ) {
                    transfers.start(record.keyOf(userId))
                }
            }

            OrderStep.ORDER_AGAIN -> {
                startDownload(userId, record.mediaLinkId, record.title, record.quality, record.keptFor)
            }

            OrderStep.RELEASE -> {
                client.downloads.deleteOrder(record.mediaLinkId, checkNotNull(record.order))
                updateRecord(userId, record.mediaLinkId) { it.copy(info = it.info.copy(conversion = null), order = null) }
            }
        }
    }

    private fun DownloadInfo.with(conversion: DownloadConversion) = copy(size = conversion.size ?: size, conversion = conversion)

    private suspend fun keepEpisodes(
        userId: UserId,
        show: KeptShow,
    ) {
        // Nothing is deleted because of a show that can't be found at the moment.
        val next = client.downloads.getNext(userId, show.id, show.count) ?: return
        val nextIds = next.files.map { it.mediaLinkId }.toSet()
        // While a disk of the server is disconnected, there are fewer files.
        val isFull = nextIds.size == show.count
        val content = contentOf(userId) ?: return
        content.records.values
            .filter { it.keptFor == show.id && it.mediaLinkId !in playing.value }
            .filter { record ->
                val isStarted = content.progress.positionOf(record.mediaLinkId) != null
                record.mediaLinkId in next.watched || (isFull && !isStarted && record.mediaLinkId !in nextIds)
            }.forEach { removeDownload(userId, it.mediaLinkId) }
        var failure: DownloadException? = null
        next.files.filter { it.mediaLinkId !in content.records && it.mediaLinkId !in show.removed }.forEach { file ->
            try {
                startDownload(userId, file.mediaLinkId, next.titleOf(file), content.settings.quality, keptFor = show.id)
            } catch (e: DownloadException) {
                // The others may still work.
                if (failure == null) failure = e
            }
        }
        failure?.let { throw it }
    }

    private fun DownloadSettings.withoutFile(
        showId: MetadataId,
        mediaLinkId: MediaLinkId,
    ) = copy(shows = shows.map { if (it.id == showId) it.copy(removed = it.removed + mediaLinkId) else it })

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
            client.downloads.rememberTracks(userId, record.mediaLinkId, record.info.originalVersion, record.tracks)
            updateRecord(userId, record.mediaLinkId) { if (it.tracks == record.tracks) it.copy(hasUnsentTracks = false) else it }
        }
    }

    private suspend fun syncNow(userId: UserId) {
        checkFiles(userId)
        // A download that is only started in part would never continue.
        withContext(NonCancellable) {
            contentOf(userId)?.settings?.shows.orEmpty().forEach { show ->
                attempt("keep the episodes of a show") { keepEpisodes(userId, show) }
            }
            followOrders(userId)
        }
    }

    private suspend fun checkFiles(userId: UserId) {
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
        val isOutdated = check.version != null && check.version != record.info.originalVersion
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
                    settings = files.readJson<DownloadSettings>(settingsPathOf(userId)) ?: DownloadSettings(),
                ).also { transfers.setKeepsEpisodes(it.settings.shows.isNotEmpty()) }
            }
        }

    private fun settingsPathOf(userId: UserId) = "$userId/$SETTINGS_FILE"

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
                if (changed.settings != current.settings) files.write(settingsPathOf(userId), json.encodeToString(changed.settings))
                content.value = changed
                true
            }
        }

    private fun DownloadRecord.toItem(
        content: Content,
        states: Map<DownloadKey, TransferState>,
    ): DownloadItem {
        val state = stateOf(content.userId, states)
        return DownloadItem(this, state.status, state.progress, content.progress.positionOf(mediaLinkId))
    }

    private fun DownloadRecord.stateOf(
        userId: UserId,
        states: Map<DownloadKey, TransferState>,
    ): TransferState {
        val transfer = states[keyOf(userId)]
        val conversion = info.conversion
        return when {
            isOutdated && transfer?.status != DownloadStatus.Complete -> {
                TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.REPLACED), transfer?.progress ?: 0f)
            }

            transfer != null -> {
                transfer
            }

            // The app can have ended before the transfer was started.
            conversion == null -> {
                TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.OTHER))
            }

            else -> {
                when (conversion.state) {
                    DownloadConversion.State.QUEUED -> {
                        TransferState(DownloadStatus.Preparing(isRunning = false))
                    }

                    DownloadConversion.State.RUNNING -> {
                        TransferState(DownloadStatus.Preparing(isRunning = conversion.problem == null), conversion.progress)
                    }

                    DownloadConversion.State.READY -> {
                        TransferState(DownloadStatus.Waiting(DownloadStatus.Waiting.Reason.QUEUE))
                    }

                    DownloadConversion.State.FAILED -> {
                        TransferState(DownloadStatus.Failed(DownloadStatus.Failed.Reason.CONVERSION))
                    }
                }
            }
        }
    }

    private fun DownloadRecord.toPlaybackState(
        userId: UserId,
        position: Duration,
        updatedAt: Instant,
    ) = PlaybackState(
        id = PlaybackStateId("offline"),
        mediaLinkId = mediaLinkId,
        metadataId = title.mediaId,
        userId = userId,
        position = position,
        runtime = info.runtime,
        createdAt = updatedAt,
        updatedAt = updatedAt,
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
