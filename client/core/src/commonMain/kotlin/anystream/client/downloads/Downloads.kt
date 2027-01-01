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
import anystream.client.SeekPreviews
import anystream.client.api.PROXY_ERRORS
import anystream.client.api.PlaybackSessionException
import anystream.client.api.PlaybackSessionHandle
import anystream.client.json
import anystream.models.Lyrics
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.SubtitleCues
import anystream.models.SubtitleTrack
import anystream.models.TrackChoice
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.VideoQuality
import anystream.models.api.AudiobookResponse
import anystream.models.api.DownloadCheck
import anystream.models.api.DownloadConversion
import anystream.models.api.DownloadInfo
import anystream.models.api.EpisodeResponse
import anystream.models.api.MAX_DOWNLOAD_ITEMS
import anystream.models.api.PlaybackProgress
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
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
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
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
private const val AUDIO_FILE = "audio.json"
private const val PREVIEWS_FILE = "previews.bif"
private const val LYRICS_FILE = "lyrics.json"

/** No media link has such an id. */
private const val ARTWORK_DIRECTORY = ".artwork"

/** The type of a poster, a cover, and the picture of an episode. */
private const val POSTER = "poster"
private const val POSTER_WIDTH = 640
private const val BACKDROP_WIDTH = 1280

/** For other apps and the system. */
private const val RESERVED_BYTES = 500L * 1024 * 1024

private val SAVE_INTERVAL = 5.seconds
private val SUBTITLE_RETRY_INTERVAL = 5.seconds
private const val MAX_SUBTITLE_REQUESTS = 60

/** At the same time, so that the rest of the app and the files themselves don't wait. */
private const val MAX_EXTRA_REQUESTS = 2

/** While something is played, without a connection it isn't tried all the time. */
private val SEND_TIMEOUT = 5.seconds
private val SEND_RETRY_INTERVAL = 30.seconds

/** The position of another device is worth a moment, but not a long wait without a connection. */
private val REFRESH_TIMEOUT = 2.seconds

/** How often to ask for a file that the server converts, only while the app runs. */
private val ORDER_INTERVAL = 5.seconds
private val ORDER_RETRY_INTERVAL = 30.seconds

private val SAFE_NAME = "[A-Za-z0-9_-]+".toRegex()

private class Artwork(
    val type: String,
    /** Of the title. */
    val id: MetadataId,
    val width: Int = POSTER_WIDTH,
) {
    val name: String get() = "${id.value}-$type"
}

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
        val audio: List<AudioDownload> = emptyList(),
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

    /** By session, as a file can start again before its last one has ended. They are not removed meanwhile, except by the user. */
    private val playing = MutableStateFlow<Map<Deferred<Unit>, MediaLinkId>>(emptyMap())

    /** Whose extras are loaded at the moment, and whether they were requested again since. */
    private val loadingExtras = MutableStateFlow<Map<DownloadKey, Boolean>>(emptyMap())
    private val extraRequests = Semaphore(MAX_EXTRA_REQUESTS)
    private val artworkLock = Mutex()

    /** Whose files the server is asked about. */
    private val startingAudio = MutableStateFlow<Set<AudioDownload.Key>>(emptySet())

    /** Movies and episodes, see [inListOrder]. Null until it is known, and when nobody is signed in. */
    val items: StateFlow<List<DownloadItem>?> =
        combine(content, transfers.states) { content, states ->
            if (content == null || states == null) {
                null
            } else {
                content.records.values
                    .filter { it.audio == null }
                    .inListOrder()
                    .map { it.toItem(content, states) }
            }
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    /** Albums, playlists and audiobooks, the last one that was added is first. Null like [items]. */
    val audio: StateFlow<List<AudioDownloadItem>?> =
        combine(content, transfers.states, startingAudio) { _, _, _ ->
            // Each can be older than the others here, and a download that has just started would look like a failed one.
            val starting = startingAudio.value
            val content = content.value
            val states = transfers.states.value
            if (content == null || states == null) {
                null
            } else {
                val files = content.records.values
                    .filter { it.audio != null }
                    .map { it.toItem(content, states) }
                content.audio.map { download ->
                    val progress = download.book?.run { content.progress.books[book.id] }
                    download.withProgress(progress).toItem(files, download.key in starting)
                }
            }
        }.distinctUntilChanged().stateIn(scope, SharingStarted.Eagerly, null)

    /** How many titles and playlists there are. */
    val count: Flow<Int> get() = combine(items, audio) { items, audio -> items.orEmpty().size + audio.orEmpty().size }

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
            // Pictures can wait for the same connection as the file.
            var known: Set<DownloadKey>? = null
            transfers.states
                .filterNotNull()
                .map { states -> states.filterValues { it.status == DownloadStatus.Complete }.keys }
                .distinctUntilChanged()
                .collect { complete ->
                    known?.let { complete - it }?.forEach { loadExtrasLater(it.userId, it.mediaLinkId) }
                    known = complete
                }
        }
        scope.launch {
            combine(content, transfers.states, playing) { content, states, playing ->
                if (content == null || states == null) return@combine emptyList<DownloadKey>()
                content.records.values
                    .filter { it.previous != null && it.mediaLinkId !in playing.values }
                    .map { it.keyOf(content.userId) }
                    .filter { states[it]?.status == DownloadStatus.Complete }
            }.collect { keys ->
                keys.forEach { key -> attempt("remove a file that was replaced") { runTask { removePrevious(key) } } }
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
        val content = awaitContent() ?: throw DownloadException("Sign in to save titles to this device.")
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
        val userId = awaitContent()?.userId ?: throw DownloadException("Sign in to save titles to this device.")
        // What the user has removed doesn't return with another number.
        val removed = contentOf(userId)
            ?.settings
            ?.shows
            ?.find { it.id == showId }
            ?.removed
            .orEmpty()
        val show = KeptShow(showId, name, count, removed).takeIf { count > 0 }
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
            throw DownloadException("Episodes will be saved when the server is available again.")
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
     * @return false when something couldn't be sent because there is no connection, or the server isn't available for the moment.
     */
    suspend fun sync(): Boolean {
        val userId = awaitContent()?.userId ?: return true
        val isDone = trySending(userId) { syncNow(userId) }
        if (isDone) syncAudio(userId)
        return isDone
    }

    /** @throws DownloadException with a message for the user, the files that work are downloaded nevertheless. */
    suspend fun startAudio(download: AudioDownload) {
        val userId = awaitContent()?.userId ?: throw DownloadException("Sign in to save titles to this device.")
        val book = download.book?.book
        startingAudio.update { it + download.key }
        change(userId) { content ->
            content.copy(
                audio = listOf(download.withProgress(null)) + content.audio.filterNot { it.key == download.key },
                progress = if (book == null) content.progress else content.progress.withBook(book.id, book.progress),
            )
        }
        downloadAudio(userId, download.key, isRetry = true)
    }

    /** Continue after a failure, or replace files by those that the server has now. */
    suspend fun retryAudio(key: AudioDownload.Key) {
        downloadAudio(awaitContent()?.userId ?: return, key, isRetry = true)
    }

    /** Files that belong to another album or playlist on this device stay. */
    suspend fun removeAudio(key: AudioDownload.Key) =
        runTask {
            val userId = awaitContent()?.userId ?: return@runTask
            change(userId) { content -> content.copy(audio = content.audio.filterNot { it.key == key }) }
            removeUnusedAudio(userId)
        }

    /**
     * A book of this device with the latest position, null when it isn't there. Other devices can have changed the
     * position, but nobody waits long for a server that doesn't answer.
     */
    suspend fun openBook(bookId: MetadataId): AudiobookResponse? {
        val userId = awaitContent()?.userId ?: return null
        val key = AudioDownload.Key(AudioDownload.Kind.AUDIOBOOK, bookId.value)
        if (contentOf(userId)?.findAudio(key) == null) return null
        withTimeoutOrNull(REFRESH_TIMEOUT) {
            trySending(userId) {
                sendPlayed(userId)
                refreshAudio(userId, key)
            }
        }
        return contentOf(userId)?.run { findAudio(key)?.withProgress(progress.books[bookId])?.book }
    }

    /** @return false when there is something to send, but no connection or a server that isn't available for the moment. */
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
            val status = (e as? AnyStreamClientException)?.response?.status
            (status != null && status !in PROXY_ERRORS) || contentOf(userId)?.hasUnsent != true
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
        val userId = client.user.authedUser()?.id ?: return null
        val closeRequested = CompletableDeferred<Unit>()
        // Before the file is chosen, as one that was replaced is only deleted while nobody plays it.
        playing.update { it + (closeRequested to mediaLinkId) }
        val record = contentOf(userId)
            ?.records
            ?.get(mediaLinkId)
            ?.versions
            ?.find { isComplete(it.keyOf(userId)) }
        if (record == null) {
            playing.update { it - closeRequested }
            return null
        }
        val key = record.keyOf(userId)

        val initialState = CompletableDeferred<PlaybackState>()
        val source = CompletableDeferred<PlaybackSource>()
        val failure = MutableStateFlow<PlaybackSessionException?>(null)
        val latestPosition = MutableStateFlow<Duration?>(null)
        // Outlives the scope so that the last position is stored.
        val job = this.scope.launch {
            launch {
                closeRequested.await()
                initialState.cancel()
                source.cancel()
            }
            try {
                // The player for music and books says where to start.
                if (record.audio == null) {
                    withTimeoutOrNull(REFRESH_TIMEOUT) { trySending(userId) { checkFiles(userId) } }
                }
                if (choice != null) saveTracks(userId, mediaLinkId, choice)
                val latest = contentOf(userId)?.progress?.findLatest(mediaLinkId)
                val position = latest?.position ?: ZERO
                initialState.complete(record.toPlaybackState(userId, position, latest?.updatedAt ?: clock.now()))
                source.complete(createSource(key, record, choice))
                val isMusic = record.audio != null && record.audio != AudioDownload.Kind.AUDIOBOOK
                // Nobody continues a track.
                if (isMusic) closeRequested.await() else record(userId, record, position, latestPosition, closeRequested)
                playing.update { it - closeRequested }
                if (!isMusic) syncOrRequest()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = PlaybackSessionException("Couldn't open the saved file.", e)
                failure.value = error
                initialState.completeExceptionally(error)
                source.completeExceptionally(error)
            } finally {
                playing.update { it - closeRequested }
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
                // It can be for the version that is replaced, whose tracks are others.
                if (played == null || played.previous != null || played.tracks.with(choice) == played.tracks) return@change content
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
            if (change(userId) { it.copy(progress = it.progress.with(progress).withBooks(it.audio, progress)) }) return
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

    /** @param isAutomatic whether nobody asked for it right now. What can be played is never given up for it then. */
    private suspend fun startDownload(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        title: DownloadTitle,
        quality: VideoQuality?,
        keptFor: MetadataId? = null,
        audio: AudioDownload.Kind? = null,
        isAutomatic: Boolean = false,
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
                    HttpStatusCode.UnprocessableEntity -> "This device can't play the file, and the server can't transcode it for you."
                    HttpStatusCode.NotFound -> "This file isn't on the server anymore."
                    HttpStatusCode.TooManyRequests -> "The server is already transcoding too many files for your devices. Try again later."
                    else -> "The server couldn't send the file. Try again later."
                },
                stopsOthers = e.response == null,
            )
        }
        val states = transfers.states.filterNotNull().first()
        val key = DownloadKey(userId, mediaLinkId, info.version)
        // Others that continue on their own were promised space, too.
        val missing = contentOf(userId)
            ?.records
            ?.values
            .orEmpty()
            .filter { it.mediaLinkId != mediaLinkId }
            .sumOf { record ->
                val state = record.stateOf(userId, states)
                if (state.status.continues) record.info.size - state.receivedBytes else 0
            }
        val versions = existing?.versions.orEmpty()
        val replaced = versions.filter { it.keyOf(userId) != key }

        fun List<DownloadRecord>.receivedBytes() = sumOf { states[it.keyOf(userId)]?.receivedBytes ?: 0L }
        val free = transfers.freeSpace()
        val needed = info.size - (states[key]?.receivedBytes ?: 0L) + missing + RESERVED_BYTES
        if (free + replaced.receivedBytes() < needed) {
            throw DownloadException("There isn't enough free space on this device.", stopsOthers = true)
        }
        // There was space for both when it was started, and not every system tells how much of an interrupted file is there.
        val hasSpaceForBoth = existing?.keyOf(userId) == key &&
            states[key]?.run { status != DownloadStatus.Failed(DownloadStatus.Failed.Reason.SPACE) } == true
        // What can be played stays until the new file is complete, unless there is only space for one of them.
        val previous = replaced
            .find { states[it.keyOf(userId)]?.status == DownloadStatus.Complete }
            ?.takeIf { isAutomatic || hasSpaceForBoth || free + (replaced - it).receivedBytes() >= needed }
        val dropped = replaced - setOfNotNull(previous)
        val kept = versions.find { it.keyOf(userId) == key }
        // Tracks mean the same only in the same file.
        val same = versions.find { it.info.originalVersion == info.originalVersion }
        val record = DownloadRecord(
            mediaLinkId = mediaLinkId,
            title = title,
            info = if (kept == null) info else info.withTracksOf(kept.info),
            createdAt = existing?.createdAt ?: clock.now(),
            tracks = same?.tracks ?: TrackChoice(),
            hasUnsentTracks = same?.hasUnsentTracks == true,
            quality = quality,
            order = order.takeIf { info.conversion != null },
            keptFor = keptFor,
            audio = audio ?: existing?.audio,
            extras = when {
                kept != null -> kept.extras.copy(version = 0)

                existing == null -> StoredExtras()

                // The pictures belong to the title, everything else has the same names for each version.
                else -> StoredExtras(artwork = previous?.extras?.artwork.orEmpty(), directory = info.version)
            },
            previous = previous?.copy(previous = null),
        )
        val isStored = change(userId, { writeRecord(userId, record) }) { content ->
            deleteExtras(userId, dropped, record)
            content.copy(records = content.records + (mediaLinkId to record)).also(::removeUnusedArtwork)
        }
        // Another user has signed in.
        if (!isStored) return
        dropped.forEach { transfers.remove(it.keyOf(userId)) }
        val isReady = info.conversion?.run { state == DownloadConversion.State.READY } ?: true
        if (isReady && states[key]?.status != DownloadStatus.Complete) transfers.start(key)
        loadExtrasLater(userId, mediaLinkId)
    }

    private suspend fun removeDownload(
        userId: UserId,
        mediaLinkId: MediaLinkId,
    ) {
        val record = contentOf(userId)?.records?.get(mediaLinkId) ?: return
        change(userId, { files.delete(pathOf(userId, mediaLinkId)) }) { content ->
            content.copy(records = content.records - mediaLinkId).also(::removeUnusedArtwork)
        }
        record.versions.forEach { transfers.remove(it.keyOf(userId)) }
        scope.launch { release(record) }
    }

    /** The new file is complete, so the one that it replaces isn't needed any longer. */
    private suspend fun removePrevious(key: DownloadKey) {
        val previous = findRecord(key)?.previous ?: return
        if (!isComplete(key) || key.mediaLinkId in playing.value.values) return
        updateRecord(key) { record ->
            record.copy(previous = null).also { deleteExtras(key.userId, listOf(previous), it) }
        }
        // Another user can have signed in.
        if (findRecord(key)?.let { it.previous == null } == true) transfers.remove(previous.keyOf(key.userId))
    }

    /** Deletes what is stored besides the media files of [dropped]. What belongs to the versions of [record] stays. */
    private fun deleteExtras(
        userId: UserId,
        dropped: List<DownloadRecord>,
        record: DownloadRecord,
    ) {
        val folder = pathOf(userId, record.mediaLinkId)
        val kept = record.versions.mapNotNull { it.extras.directory } + RECORD_FILE
        dropped.forEach { version ->
            val names = version.extras.directory?.let { listOf(it) } ?: files.list(folder).filter { it !in kept }
            names.forEach { files.delete("$folder/$it") }
        }
    }

    /** What is left of earlier versions, unless one of the present ones is stored in the same place. */
    private fun deleteUnusedExtras(
        userId: UserId,
        record: DownloadRecord,
    ) {
        val used = record.versions.map { it.extras.directory ?: return } + RECORD_FILE
        val folder = pathOf(userId, record.mediaLinkId)
        files.list(folder).filter { it !in used }.forEach { files.delete("$folder/$it") }
    }

    private fun isComplete(key: DownloadKey): Boolean =
        transfers.states.value
            ?.get(key)
            ?.status == DownloadStatus.Complete

    private fun removeUnusedArtwork(content: Content) {
        val used = content.records.values
            .flatMap { it.extras.artwork.keys }
            .toSet()
        val directory = artworkPathOf(content.userId)
        files.list(directory).filterNot(used::contains).forEach { files.delete("$directory/$it") }
    }

    /** @param isRetry whether files that failed or were replaced are downloaded again, and not only those that are missing. */
    private suspend fun downloadAudio(
        userId: UserId,
        key: AudioDownload.Key,
        isRetry: Boolean,
    ): Unit =
        withContext(NonCancellable) {
            startingAudio.update { it + key }
            try {
                var failure: DownloadException? = null
                contentOf(userId)?.findAudio(key)?.mediaLinkIds.orEmpty().forEach { id ->
                    try {
                        // The user can do something else between the files of a long playlist.
                        runTask { downloadAudioFile(userId, key, id, isRetry) }
                    } catch (e: DownloadException) {
                        if (e.stopsOthers) throw e
                        if (failure == null) failure = e
                    }
                }
                failure?.let { throw it }
            } finally {
                startingAudio.update { it - key }
            }
        }

    private suspend fun downloadAudioFile(
        userId: UserId,
        key: AudioDownload.Key,
        mediaLinkId: MediaLinkId,
        isRetry: Boolean,
    ) {
        val content = contentOf(userId) ?: return
        // It can have been removed meanwhile.
        val download = content.findAudio(key)?.takeIf { mediaLinkId in it.mediaLinkIds } ?: return
        val record = content.records[mediaLinkId]
        if (record != null) {
            val status = transfers.states.value
                ?.get(record.keyOf(userId))
                ?.status
            val isFine = status != null && status !is DownloadStatus.Failed && !record.isOutdated
            if (!isRetry || isFine) return
        }
        startDownload(userId, mediaLinkId, download.titleOf(mediaLinkId), quality = null, audio = key.kind)
    }

    /** Playlists change, and what a server has scanned later belongs to an album or book as well. */
    private suspend fun syncAudio(userId: UserId) {
        contentOf(userId)?.audio.orEmpty().map { it.key }.forEach { key ->
            attempt("update an album, playlist or book") { runTask { refreshAudio(userId, key) } }
            attempt("download missing files") { downloadAudio(userId, key, isRetry = false) }
        }
        runTask { removeUnusedAudio(userId, except = playing.value.values.toSet()) }
    }

    private suspend fun refreshAudio(
        userId: UserId,
        key: AudioDownload.Key,
    ) {
        val fresh = when (key.kind) {
            AudioDownload.Kind.ALBUM -> client.music.getAlbum(MetadataId(key.id)).toAudioDownload()
            AudioDownload.Kind.PLAYLIST -> client.musicPlaylists.get(UserListId(key.id)).toAudioDownload()
            AudioDownload.Kind.AUDIOBOOK -> client.audiobooks.getBook(MetadataId(key.id)).toAudioDownload()
        }
        // The answer could be for another user.
        if (client.user.authedUser()?.id != userId) return
        val lost = contentOf(userId)?.findAudio(key)?.mediaLinkIds.orEmpty() - fresh.mediaLinkIds.toSet()
        // While a disk of the server is disconnected, its files aren't there.
        val missing = lost
            .chunked(MAX_DOWNLOAD_ITEMS)
            .flatMap { client.downloads.check(userId, it) }
            .filter { it.isAllowed && it.version == null }
            .map { it.mediaLinkId }
            .toSet()
        change(userId) { content ->
            val current = content.findAudio(key) ?: return@change content
            val updated = current.updatedBy(fresh, missing)
            val book = fresh.book?.book
            val ids = current.mediaLinkIds.toSet()
            val isAhead = playing.value.values.any(ids::contains) || content.progress.unsent.any { it.mediaLinkId in ids }
            content.copy(
                audio = content.audio.map { if (it.key == key) updated else it },
                progress = when {
                    book == null || missing.isNotEmpty() || isAhead -> content.progress
                    else -> content.progress.withBook(book.id, book.progress)
                },
            )
        }
    }

    /** @param except what the player still needs. */
    private suspend fun removeUnusedAudio(
        userId: UserId,
        except: Set<MediaLinkId> = emptySet(),
    ) {
        val content = contentOf(userId) ?: return
        val used = content.audio.flatMap { it.mediaLinkIds }.toSet() + except
        content.records.values
            .filter { it.audio != null && it.mediaLinkId !in used }
            .forEach { removeDownload(userId, it.mediaLinkId) }
    }

    private fun Content.findAudio(key: AudioDownload.Key): AudioDownload? = audio.find { it.key == key }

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
                startDownload(userId, record.mediaLinkId, record.title, record.quality, record.keptFor, isAutomatic = true)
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
            .filter { it.keptFor == show.id && it.mediaLinkId !in playing.value.values }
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
            .filter { key ->
                contentOf(userId)?.run { records[key.mediaLinkId]?.versions.orEmpty().none { it.keyOf(userId) == key } } == true
            }.forEach(transfers::remove)
        change(userId) { content -> content.also { it.records.values.forEach { record -> deleteUnusedExtras(userId, record) } } }
    }

    private suspend fun applyCheck(
        userId: UserId,
        record: DownloadRecord,
        check: DownloadCheck,
    ) {
        if (!check.isAllowed) {
            change(userId) { content -> content.copy(audio = content.audio.mapNotNull { it.without(record.mediaLinkId) }) }
            return removeDownload(userId, record.mediaLinkId)
        }
        val isOutdated = check.version != null && check.version != record.info.originalVersion
        if (isOutdated != record.isOutdated) updateRecord(userId, record.mediaLinkId) { it.copy(isOutdated = isOutdated) }
        if (isOutdated || check.version == null) return
        val status = transfers.states.value
            ?.get(record.keyOf(userId))
            ?.status
        if (status is DownloadStatus.Failed && status.reason == DownloadStatus.Failed.Reason.OTHER) transfers.start(record.keyOf(userId))
        loadExtrasLater(userId, record.mediaLinkId, check.extras)
    }

    /**
     * Everything that a player uses besides the file. The server can need minutes for it, and finds or creates some of it days
     * later. What fails is tried again with the next sync.
     *
     * @param revision of what the server has now, null when it isn't known.
     */
    private fun loadExtrasLater(
        userId: UserId,
        mediaLinkId: MediaLinkId,
        revision: String? = null,
    ) {
        val record = contentOf(userId)?.records?.get(mediaLinkId)?.takeUnless { it.hasExtras(revision) } ?: return
        val key = record.keyOf(userId)
        if (key in loadingExtras.getAndUpdate { it + (key to (key in it)) }) return
        scope.launch {
            try {
                loadExtras(key, revision)
            } finally {
                val isRequested = loadingExtras.getAndUpdate { it - key }[key] == true
                // What couldn't be loaded before can be possible now, like pictures with another connection.
                if (isRequested) loadExtrasLater(userId, mediaLinkId)
            }
        }
    }

    private suspend fun loadExtras(
        key: DownloadKey,
        revision: String?,
    ) {
        val known = findRecord(key) ?: return
        val isLatest = revision == null || known.audio != null || revision == known.info.extras || attempt("update a download") {
            val latest = extraRequests.withPermit { client.downloads.getExtras(key.mediaLinkId) }
            if (latest.version == known.info.originalVersion) {
                updateRecord(key) { it.copy(info = it.info.with(latest), extras = it.extras.copy(version = 0)) }
            }
        }
        val record = findRecord(key) ?: return
        val isComplete = coroutineScope {
            listOf(
                async { loadSubtitles(key, record) },
                async { loadPictures(key, record) },
                async { attempt("load lyrics") { loadLyrics(key, record) } },
                async { attempt("find the next episode") { findAdjacentEpisodes(key, record) } },
            ).awaitAll().all { it }
        }
        if (isLatest && isComplete) {
            attempt("store a download") { updateRecord(key) { it.copy(extras = it.extras.copy(version = EXTRAS_VERSION)) } }
        }
    }

    private suspend fun loadSubtitles(
        key: DownloadKey,
        record: DownloadRecord,
    ): Boolean =
        record.info.source.subtitleTracks
            .mapIndexed { index, track ->
                track.url == null || attempt("load subtitles") { loadFile(key, subtitleFile(index)) { awaitSubtitles(key, track) } }
            }.all { it }

    private suspend fun awaitSubtitles(
        key: DownloadKey,
        track: SubtitleTrack,
    ): ByteArray? {
        repeat(MAX_SUBTITLE_REQUESTS) {
            if (findRecord(key) == null) return null
            val answer = findOnServer { listOfNotNull(client.downloads.getSubtitles(track)) } ?: return null
            answer.firstOrNull()?.let { return json.encodeToString(it).encodeToByteArray() }
            delay(SUBTITLE_RETRY_INTERVAL)
        }
        error("The server didn't finish reading them")
    }

    /** They need more than the rest, so the user can want to wait for another connection. */
    private suspend fun loadPictures(
        key: DownloadKey,
        record: DownloadRecord,
    ): Boolean {
        if (!withContext(background) { transfers.canLoadPictures() && transfers.freeSpace() > RESERVED_BYTES }) return false
        val hasArtwork = findArtwork(key, record).map { attempt("load artwork") { loadArtwork(key, it) } }.all { it }
        val previewsUrl = record.info.source.previewsUrl ?: return hasArtwork
        return attempt("load the pictures for seeking") {
            loadFile(key, PREVIEWS_FILE) { findOnServer { client.downloads.getPreviews(previewsUrl) } }
        } && hasArtwork
    }

    /** Those that the players show, and what is needed for a page about the title. */
    private fun findArtwork(
        key: DownloadKey,
        record: DownloadRecord,
    ): List<Artwork> {
        val title = record.title
        val pictures = if (record.audio == null) {
            listOfNotNull(
                Artwork(POSTER, title.rootId),
                Artwork("backdrop", title.rootId, BACKDROP_WIDTH),
                Artwork("logo", title.rootId),
                // The picture of an episode.
                title.episode?.let { Artwork(POSTER, title.mediaId) },
            )
        } else {
            contentOf(key.userId)
                ?.audio
                .orEmpty()
                .flatMap { it.coversOf(key.mediaLinkId) }
                .distinct()
                .map { Artwork(POSTER, it) }
        }
        return pictures.filter { SAFE_NAME.matches(it.id.value) }
    }

    private suspend fun loadArtwork(
        key: DownloadKey,
        artwork: Artwork,
    ) {
        val name = artwork.name
        if (findRecord(key)?.run { name in extras.artwork } != false) return
        // One after the other, as files that are downloaded together often have the same.
        artworkLock.withLock {
            val existingSize = contentOf(key.userId)?.records?.values?.firstNotNullOfOrNull { it.extras.artwork[name] }
            val picture = if (existingSize != null) {
                null
            } else {
                findOnServer { client.images.load(artwork.type, artwork.id, artwork.width) } ?: return
            }
            updateRecord(key) { record ->
                val directory = artworkPathOf(key.userId)
                if (picture != null) {
                    files.write("$directory/$name", picture)
                } else {
                    check(name in files.list(directory)) { "It was removed with another download" }
                }
                val size = existingSize ?: picture?.size?.toLong() ?: 0
                record.copy(extras = record.extras.copy(artwork = record.extras.artwork + (name to size)))
            }
        }
    }

    private suspend fun loadLyrics(
        key: DownloadKey,
        record: DownloadRecord,
    ) {
        if (record.audio != AudioDownload.Kind.ALBUM && record.audio != AudioDownload.Kind.PLAYLIST) return
        loadFile(key, LYRICS_FILE) {
            findOnServer { client.music.getLyrics(key.mediaLinkId) }?.let { json.encodeToString(it).encodeToByteArray() }
        }
    }

    /** The numbers don't tell whether a season follows without a gap. */
    private suspend fun findAdjacentEpisodes(
        key: DownloadKey,
        record: DownloadRecord,
    ) {
        if (record.title.episode == null) return
        val episode = findOnServer { client.library.findMediaLink(key.mediaLinkId) }?.metadata as? EpisodeResponse ?: return
        val previous = episode.previousPlayable?.mediaLinkId
        val next = episode.nextPlayable?.mediaLinkId
        updateRecord(key) { it.copy(extras = it.extras.copy(previousEpisode = previous, nextEpisode = next)) }
    }

    /** @param load only called when the file isn't there, returns null when it doesn't exist. */
    private suspend fun loadFile(
        key: DownloadKey,
        name: String,
        load: suspend () -> ByteArray?,
    ) {
        val known = findRecord(key)?.takeIf { name !in it.extras.files } ?: return
        // Earlier versions of the app haven't listed what they stored.
        val bytes = withContext(background) { files.readBytes("${known.directoryOf(key.userId)}/$name") } ?: load() ?: return
        updateRecord(key) { record ->
            files.write("${record.directoryOf(key.userId)}/$name", bytes)
            record.copy(extras = record.extras.copy(files = record.extras.files + (name to bytes.size.toLong())))
        }
    }

    /** Null when the server doesn't have it, then it isn't tried again. */
    private suspend fun <T : Any> findOnServer(load: suspend () -> T): T? =
        try {
            extraRequests.withPermit { load() }
        } catch (e: AnyStreamClientException) {
            if (e.response?.status != HttpStatusCode.NotFound) throw e
            null
        }

    /** Null when it was removed or replaced. */
    private fun findRecord(key: DownloadKey): DownloadRecord? =
        contentOf(key.userId)?.records?.get(key.mediaLinkId)?.takeIf { it.keyOf(key.userId) == key }

    private suspend fun updateRecord(
        key: DownloadKey,
        update: (DownloadRecord) -> DownloadRecord,
    ) = updateRecord(key.userId, key.mediaLinkId) { if (it.keyOf(key.userId) == key) update(it) else it }

    /** The address of a picture for a download, null when this device doesn't have it. */
    fun findArtworkUrl(
        imageType: String,
        id: MetadataId,
    ): String? {
        val content = content.value?.takeIf { it.userId == client.user.authedUser()?.id } ?: return null
        val name = Artwork(imageType, id).name
        if (content.records.values.none { name in it.extras.artwork }) return null
        return files.urlOf("${artworkPathOf(content.userId)}/$name")
    }

    /** Null when this device doesn't have them. */
    suspend fun findLyrics(mediaLinkId: MediaLinkId): Lyrics? {
        val userId = content.value?.userId?.takeIf { it == client.user.authedUser()?.id } ?: return null
        val versions = contentOf(userId)
            ?.records
            ?.get(mediaLinkId)
            ?.versions
            .orEmpty()
        return withContext(background) {
            versions.firstNotNullOfOrNull { files.readJson<Lyrics>("${it.directoryOf(userId)}/$LYRICS_FILE") }
        }
    }

    private suspend fun createSource(
        key: DownloadKey,
        record: DownloadRecord,
        choice: TrackChoice?,
    ): PlaybackSource {
        val directory = record.directoryOf(key.userId)
        val stored = withContext(background) { files.list(directory) }
        val source = record.info.source
        val subtitles = source.subtitleTracks
            .withIndex()
            .filter { (index, _) -> subtitleFile(index) in stored }
            .map { (index, track) -> track.copy(url = "$directory/${subtitleFile(index)}") }
        val audioTrack = choice?.audioTrack ?: record.tracks.audioTrack ?: source.audioTrack
        val subtitleTrack = choice?.subtitleTrack ?: record.tracks.subtitleTrack ?: source.subtitleTrack
        return source.copy(
            url = transfers.urlOf(key),
            audioTrack = audioTrack,
            subtitleTracks = subtitles,
            subtitleTrack = subtitleTrack.takeIf { id -> subtitles.any { it.id == id } },
            previewsUrl = "$directory/$PREVIEWS_FILE".takeIf { PREVIEWS_FILE in stored },
        )
    }

    private inner class Origin : PlaybackOrigin {
        /** The server can convert a file that this device can't play. */
        override suspend fun isReachable(source: PlaybackSource): Boolean {
            val record = content.value?.run {
                records.values.flatMap { it.versions }.find { transfers.urlOf(it.keyOf(userId)) == source.url }
            } ?: return false
            return withTimeoutOrNull(REFRESH_TIMEOUT * 2) { client.downloads.isReachable(record.info) } ?: false
        }

        override suspend fun getSubtitles(
            track: SubtitleTrack,
            position: Duration,
        ): SubtitleCues = withContext(background) { json.decodeFromString(checkNotNull(files.read(checkNotNull(track.url)))) }

        override suspend fun getPreviews(url: String): SeekPreviews? =
            withContext(background) {
                try {
                    files.readBytes(url)?.let { SeekPreviews.parse(it) }
                } catch (e: Exception) {
                    println("[downloads] failed to read the pictures for seeking: $e")
                    null
                }
            }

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
                    audio = files.readJson<List<AudioDownload>>(audioPathOf(userId)).orEmpty(),
                ).also { transfers.setKeepsEpisodes(it.settings.shows.isNotEmpty()) }
            }
        }

    private fun settingsPathOf(userId: UserId) = "$userId/$SETTINGS_FILE"

    private fun artworkPathOf(userId: UserId) = "$userId/$ARTWORK_DIRECTORY"

    private fun audioPathOf(userId: UserId) = "$userId/$AUDIO_FILE"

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
    ) = files.write("${pathOf(userId, record.mediaLinkId)}/$RECORD_FILE", json.encodeToString(record))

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
                if (changed.audio != current.audio) files.write(audioPathOf(userId), json.encodeToString(changed.audio))
                content.value = changed
                true
            }
        }

    private fun DownloadRecord.toItem(
        content: Content,
        states: Map<DownloadKey, TransferState>,
    ): DownloadItem {
        val state = stateOf(content.userId, states)
        val playable = previous?.takeIf { states[it.keyOf(content.userId)]?.status == DownloadStatus.Complete }
        return DownloadItem(copy(previous = playable), state.status, state.progress, content.progress.positionOf(mediaLinkId))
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

    /** The names of the stored files depend on the order of the tracks. */
    private fun DownloadInfo.withTracksOf(known: DownloadInfo) =
        copy(source = source.copy(subtitleTracks = known.source.subtitleTracks.withNew(source.subtitleTracks)))

    /** Of everything that is stored besides the media file. */
    private fun DownloadRecord.directoryOf(userId: UserId) = listOfNotNull(pathOf(userId, mediaLinkId), extras.directory).joinToString("/")

    private fun subtitleFile(index: Int) = "subtitles-$index.json"

    private fun pathOf(
        userId: UserId,
        mediaLinkId: MediaLinkId,
    ) = "$userId/$mediaLinkId"
}
