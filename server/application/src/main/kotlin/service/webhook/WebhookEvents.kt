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
package anystream.service.webhook

import anystream.acquisition.AcquisitionChange
import anystream.acquisition.AcquisitionStates
import anystream.db.LibraryDao
import anystream.db.NamedTitlesDao
import anystream.db.StoredReleaseDao
import anystream.db.UserDao
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.OperationKind
import anystream.library.jobs.ScanState
import anystream.models.AcquisitionState
import anystream.models.MediaKind
import anystream.models.MediaRequestRow
import anystream.models.MediaType
import anystream.models.UserId
import anystream.models.api.WebhookEvent
import anystream.service.plugins.Plugins
import anystream.service.requests.RequestNotifier
import anystream.service.stream.PlaybackActivity
import anystream.service.stream.PlaybackChange
import anystream.service.stream.PlaybackMonitor
import anystream.service.stream.StreamService
import anystream.service.tasks.ServerTasks
import anystream.util.SignIn
import anystream.util.SqlSessionStorage
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

private val PLAYBACK_INTERVAL = 2.seconds
private val TITLES_INTERVAL = 1.minutes
private val JOBS_INTERVAL = 30.seconds

/** A file gets its time a moment before it is stored. */
private val STORE_TIME = 10.seconds

/** A scan that takes longer sends several messages. */
private val MAX_TITLES_WAIT = 15.minutes

/** Suggestions are only a list to look at from time to time. */
private val SUGGESTIONS_INTERVAL = 1.hours
private val SUGGESTIONS_DISTANCE = 1.days

private const val MAX_ITEMS = 50
private const val MAX_FAILED_RUNS = 200

/**
 * Tells webhooks and plugins what happens. It looks at the state of the server from time to time, so players and scans never wait
 * for it, and what happens while the server doesn't run isn't sent.
 */
@SingleIn(ServerScope::class)
@Inject
class WebhookEvents(
    private val webhooks: Webhooks,
    private val plugins: Plugins,
    private val streamService: StreamService,
    private val sessionStorage: SqlSessionStorage,
    private val userDao: UserDao,
    private val titlesDao: NamedTitlesDao,
    private val jobDao: JobDao,
    private val serverTasks: ServerTasks,
    private val acquisitionStates: AcquisitionStates,
    private val libraryDao: LibraryDao,
    private val storedReleaseDao: StoredReleaseDao,
    private val requests: RequestNotifier,
) {
    private val logger = LoggerFactory.getLogger(this::class.java)

    /** Null until they were read, those from before are not sent. */
    private var failedRuns: Set<Long>? = null
    private var failedTasks: Set<String>? = null

    suspend fun run() =
        coroutineScope {
            launch { sessionStorage.newDevices.collect { signIn -> logFailure { sendNewDevice(signIn) } } }
            launch {
                val monitor = PlaybackMonitor()
                repeatEvery(PLAYBACK_INTERVAL) {
                    monitor
                        .update(streamService.findTitleSessions(), TimeSource.Monotonic.markNow())
                        .forEach { activity -> logFailure { sendPlayback(activity) } }
                }
            }
            launch {
                var sentUntil = Clock.System.now()
                repeatEvery(TITLES_INTERVAL) { sentUntil = sendAddedTitles(sentUntil, Clock.System.now()) }
            }
            launch { repeatEvery(JOBS_INTERVAL) { sendFailedJobs() } }
            launch {
                var sentUntil = Clock.System.now()
                while (true) {
                    delay(SUGGESTIONS_INTERVAL)
                    val before = sentUntil
                    logFailure { sentUntil = sendSuggestions(sentUntil, Clock.System.now()) }
                    if (sentUntil != before) delay(SUGGESTIONS_DISTANCE)
                }
            }
            launch { acquisitionStates.changes.collect { change -> logFailure { sendDownload(change) } } }
            launch { requests.waiting.collect { request -> logFailure { sendRequest(request) } } }
        }

    private suspend fun repeatEvery(
        interval: Duration,
        block: suspend () -> Unit,
    ) {
        while (true) {
            logFailure(block)
            delay(interval)
        }
    }

    private suspend fun logFailure(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to tell webhooks about an event", e)
        }
    }

    private suspend fun isWanted(event: WebhookEvent): Boolean = plugins.wants(event) || webhooks.isWanted(event)

    /** [createMessage] is only called when somebody wants the event, and only once. */
    private suspend fun send(
        event: WebhookEvent,
        createMessage: suspend () -> WebhookMessage,
    ) {
        val message = if (plugins.wants(event)) createMessage().also(plugins::send) else null
        webhooks.send(event) { message ?: createMessage() }
    }

    internal suspend fun sendPlayback(activity: PlaybackActivity) {
        val event = when (activity.change) {
            PlaybackChange.STARTED -> WebhookEvent.PLAYBACK_STARTED
            PlaybackChange.PAUSED -> WebhookEvent.PLAYBACK_PAUSED
            PlaybackChange.RESUMED -> WebhookEvent.PLAYBACK_RESUMED
            PlaybackChange.STOPPED -> WebhookEvent.PLAYBACK_STOPPED
            PlaybackChange.WATCHED -> WebhookEvent.PLAYBACK_WATCHED
        }
        val state = activity.state
        send(event) {
            WebhookMessage(
                event = event.id,
                user = findUser(state.userId),
                playback = WebhookMessage.Playback(activity.id.value, state.position.inWholeSeconds, state.runtime.inWholeSeconds),
                title = titlesDao.find(state.metadataId)?.toMessage(),
            )
        }
    }

    internal suspend fun sendDownload(change: AcquisitionChange) {
        val download = change.acquisition
        val event = change.findEvent() ?: return
        send(event) {
            WebhookMessage(
                event = event.id,
                title = download.metadataId?.let { titlesDao.find(it) }?.toMessage(),
                download = WebhookMessage.Download(
                    id = download.id.value,
                    name = download.releaseTitle,
                    library = download.libraryId?.let { libraryDao.fetchLibrary(it) }?.name,
                    reason = download.reason?.name,
                ),
            )
        }
    }

    internal suspend fun sendRequest(request: MediaRequestRow) =
        send(WebhookEvent.REQUEST_CREATED) {
            val type = if (request.mediaKind == MediaKind.MOVIE) MediaType.MOVIE else MediaType.TV_SHOW
            WebhookMessage(
                event = WebhookEvent.REQUEST_CREATED.id,
                user = findUser(request.userId),
                // The server often doesn't have it yet.
                title = WebhookMessage.Title(
                    id = request.metadataId?.value ?: request.remoteId,
                    type = type.name,
                    name = request.title,
                    show = null,
                    season = request.season,
                    episode = null,
                ),
            )
        }

    private suspend fun sendNewDevice(signIn: SignIn) =
        send(WebhookEvent.USER_NEW_DEVICE) {
            WebhookMessage(
                event = WebhookEvent.USER_NEW_DEVICE.id,
                user = findUser(signIn.userId),
                device = WebhookMessage.Device(signIn.deviceName, signIn.client),
            )
        }

    private suspend fun findUser(id: UserId): WebhookMessage.User? {
        val user = userDao.fetchUser(id) ?: return null
        return WebhookMessage.User(id.value, user.displayName)
    }

    /** Sends all titles since [sentUntil] in one message, after a running scan. Returns until when they were sent. */
    internal suspend fun sendAddedTitles(
        sentUntil: Instant,
        now: Instant,
    ): Instant {
        val until = now - STORE_TIME
        // The clock was set back when that is in the future.
        if (until <= sentUntil) return minOf(sentUntil, now)
        if (!isWanted(WebhookEvent.TITLES_ADDED)) return until
        val isScanning = jobDao.activeOperations().any { it.kind == OperationKind.SCAN }
        if (isScanning && until - sentUntil < MAX_TITLES_WAIT) return sentUntil
        val titles = titlesDao.findAdded(sentUntil.toEpochMilliseconds(), until.toEpochMilliseconds())
        if (titles.isNotEmpty()) {
            send(WebhookEvent.TITLES_ADDED) {
                WebhookMessage(
                    event = WebhookEvent.TITLES_ADDED.id,
                    titles = titles.take(MAX_ITEMS).map { it.toMessage() },
                    count = titles.size,
                )
            }
        }
        return until
    }

    /** Sends all titles with a new suggestion since [sentUntil] in one message. Returns until when they were sent. */
    internal suspend fun sendSuggestions(
        sentUntil: Instant,
        now: Instant,
    ): Instant {
        // The clock was set back.
        if (now <= sentUntil) return now
        val titles = storedReleaseDao.findSuggested(sentUntil, now).ifEmpty { return sentUntil }
        send(WebhookEvent.RELEASES_SUGGESTED) {
            WebhookMessage(
                event = WebhookEvent.RELEASES_SUGGESTED.id,
                titles = titles.take(MAX_ITEMS).mapNotNull { titlesDao.find(it)?.toMessage() },
                count = titles.size,
            )
        }
        return now
    }

    /** Regular work is only sent once until it works again, as it is repeated all the time. */
    internal suspend fun sendFailedJobs() {
        if (!isWanted(WebhookEvent.JOB_FAILED)) {
            failedRuns = null
            failedTasks = null
            return
        }
        val runs = jobDao.listOperations(status = ScanState.Failed, limit = MAX_FAILED_RUNS)
        val tasks = serverTasks.get().filter { it.problem != null }
        val newRuns = failedRuns?.let { known -> runs.filter { it.rootJobId.value !in known } }.orEmpty()
        val newTasks = failedTasks?.let { known -> tasks.filter { it.id !in known } }.orEmpty()
        failedRuns = failedRuns.orEmpty() + runs.map { it.rootJobId.value }
        failedTasks = tasks.mapTo(mutableSetOf()) { it.id }

        val jobs = newTasks.map { WebhookMessage.Job("TASK", it.name, problem = it.problem) } +
            newRuns.map { WebhookMessage.Job(it.kind.name, it.targetPath, it.libraryName, it.lastError) }
        if (jobs.isEmpty()) return
        send(WebhookEvent.JOB_FAILED) {
            WebhookMessage(event = WebhookEvent.JOB_FAILED.id, jobs = jobs.take(MAX_ITEMS), count = jobs.size)
        }
    }
}

/** Null when nobody has to know. */
private fun AcquisitionChange.findEvent(): WebhookEvent? {
    val state = acquisition.state
    return when {
        previous == null -> WebhookEvent.DOWNLOAD_STARTED
        previous == state -> null
        state == AcquisitionState.FAILED -> WebhookEvent.DOWNLOAD_FAILED
        state == AcquisitionState.NEEDS_ATTENTION -> WebhookEvent.DOWNLOAD_NEEDS_ATTENTION
        previous != AcquisitionState.IMPORTING -> null
        state == AcquisitionState.SEEDING || state == AcquisitionState.FINISHED -> WebhookEvent.DOWNLOAD_IMPORTED
        else -> null
    }
}
