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
package anystream.service.tasks

import anystream.acquisition.importing.AcquisitionHistory
import anystream.acquisition.search.ReleaseFeeds
import anystream.acquisition.wanted.WantedDownloads
import anystream.acquisition.wanted.WantedItems
import anystream.activity.RunSource
import anystream.db.SettingsDao
import anystream.di.ServerScope
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreviewActivityTracker
import anystream.library.LibraryMaintenance
import anystream.metadata.core.RefreshScheduler
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.BackupReason
import anystream.models.api.ServerTask
import anystream.service.backup.DatabaseBackups
import anystream.service.plugins.Plugins
import anystream.service.podcast.Podcasts
import anystream.service.subtitles.SubtitleDownloader
import anystream.settings.ServerSettings
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.onTimeout
import kotlinx.coroutines.selects.select
import org.slf4j.LoggerFactory
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Changed settings and a changed clock are noticed after this time. */
private val MAX_WAIT = 1.minutes

/** Runs the regular work of the server, and tells what became of it. */
@SingleIn(ServerScope::class)
@Inject
class ServerTasks(
    private val backups: DatabaseBackups,
    private val settings: SettingsDao,
    private val libraryMaintenance: LibraryMaintenance,
    private val refreshScheduler: RefreshScheduler,
    private val previewActivity: PreviewActivityTracker,
    private val markerScheduler: MarkerScheduler,
    private val loudnessScheduler: LoudnessScheduler,
    private val subtitleDownloader: SubtitleDownloader,
    private val plugins: Plugins,
    private val podcasts: Podcasts,
    private val unusedFiles: UnusedFiles,
    private val runSource: RunSource,
    private val acquisitionHistory: AcquisitionHistory,
    private val releaseFeeds: ReleaseFeeds,
    private val wantedItems: WantedItems,
    private val wantedDownloads: WantedDownloads,
    private val libraryChannels: anystream.service.livetv.LibraryChannels,
) {
    private val start = TimeSource.Monotonic.markNow()

    private val backup =
        ScheduledTask(
            id = "backup",
            name = "Back up the database",
            description = "Backs up users, settings, metadata, and watch history. Deletes the oldest automatic backups.",
            findWait = { sinceLastStart ->
                val interval = settings.get(ServerSettings.BackupInterval)
                val sinceLastBackup = backups.findLastScheduled()?.let { Clock.System.now() - it }
                findBackupWait(interval, sinceLastBackup, sinceLastStart, start.elapsedNow())
            },
        ) {
            backups.create(BackupReason.SCHEDULED, settings.get(ServerSettings.KeptBackups))
            isWorthTelling = true
        }

    private val tasks = listOf(
        backup,
        ScheduledTask(
            id = "library-channels",
            name = "Extend channel schedules",
            description = "Keeps the next week of library programs available in the guide.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 12.hours - it } ?: ZERO },
        ) { libraryChannels.extend() },
        ScheduledTask(
            id = "libraries",
            name = "Scan libraries",
            description = "Finds new and changed files, and removes files that have been missing for a long time.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 1.hours - it } ?: ZERO },
        ) { isRequested -> libraryMaintenance.tick(scansAll = isRequested) },
        ScheduledTask(
            id = "metadata",
            name = "Refresh metadata",
            description = "Updates outdated descriptions, ratings, and artwork.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 1.minutes - it } ?: ZERO },
        ) { refreshScheduler.tick() },
        ScheduledTask(
            id = "subtitles",
            name = "Download subtitles",
            description = "Finds missing subtitles for new videos in the languages chosen in the settings.",
            findWait = { sinceLastStart ->
                // Files of removed videos are always cleaned up.
                val interval = if (subtitleDownloader.isEnabled()) 1.hours else 24.hours
                sinceLastStart?.let { interval - it } ?: (5.minutes - start.elapsedNow())
            },
        ) { subtitleDownloader.tick { done++ } },
        ScheduledTask(
            id = "podcasts",
            name = "Check for new podcast episodes",
            description = "Looks for new episodes of the podcasts that users subscribe to.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 1.hours - it } ?: (2.minutes - start.elapsedNow()) },
        ) { isRequested -> podcasts.refresh(all = isRequested) },
        ScheduledTask(
            id = "unused-files",
            name = "Delete unused files",
            description = "Deletes stored artwork, preview thumbnails, and subtitles of removed titles. Your media files aren't affected.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 24.hours - it } ?: (30.minutes - start.elapsedNow()) },
        ) { isRequested -> unusedFiles.remove(isRequested) { removed += it } },
        ScheduledTask(
            id = "recycle-bin",
            name = "Empty the recycle bin",
            description = "Deletes files that a download replaced more than 7 days ago, or earlier when a disk is almost full.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 1.hours - it } ?: (15.minutes - start.elapsedNow()) },
        ) { acquisitionHistory.cleanUp() },
        ScheduledTask(
            id = "releases",
            name = "Check for new releases",
            description = "Looks through the newest releases of the search sites for monitored movies and episodes.",
            findWait = {
                // Each site has its own time.
                if (start.elapsedNow() < 2.minutes) 2.minutes - start.elapsedNow() else releaseFeeds.findWait()
            },
        ) { isRequested -> releaseFeeds.run(all = isRequested) },
        ScheduledTask(
            id = "wanted",
            name = "Check wanted movies and shows",
            description = "Checks release dates and files of wanted movies and episodes, and removes outdated suggestions.",
            findWait = { sinceLastStart -> sinceLastStart?.let { 1.hours - it } ?: (1.minutes - start.elapsedNow()) },
        ) {
            wantedItems.repair()
            wantedDownloads.check()
        },
    )

    /** Why the last automatic backup failed. */
    val backupProblem: String? get() = backup.problem

    /** Some only start work of the libraries, which is shown on its own, and others run too often to be worth telling. */
    internal val withOwnWork: List<ScheduledTask>
        get() = tasks.filter { it.id !in setOf("libraries", "metadata", "releases", "wanted") } + plugins.tasks

    /** Those of plugins run as long as their plugin. */
    suspend fun run() = coroutineScope { tasks.forEach { launch { it.run() } } }

    suspend fun get(): List<ServerTask> {
        val activity = runSource.tasks.value
        return tasks.map { it.toView(hasStartedWork(it.id, activity)) } +
            plugins.tasks.map { it.toView() } +
            listOf(findMarkerTask(), findPreviewTask(), findLoudnessTask())
    }

    /** Returns false when there is no such task. One that is already running isn't started again. */
    fun start(id: String): Boolean = (tasks + plugins.tasks).firstOrNull { it.id == id }?.apply { request() } != null

    private fun findMarkerTask(): ServerTask {
        val files = markerScheduler.currentFiles
        return ServerTask(
            id = "markers",
            name = "Detect intros and credits",
            description = "Finds what can be skipped. Runs when no stream is transcoding.",
            isRunning = files.isNotEmpty(),
            canStart = false,
            detail = describeFiles(files.map { File(it).name }),
            lastStartedAt = null,
        )
    }

    private fun findPreviewTask(): ServerTask {
        val current = previewActivity.snapshot()
        return ServerTask(
            id = "previews",
            name = "Create preview thumbnails",
            description = "Creates the images shown when you seek. Runs when no stream is transcoding.",
            isRunning = current.isNotEmpty(),
            canStart = false,
            detail = describeFiles(current.map { it.fileName }),
            lastStartedAt = null,
        )
    }

    private fun findLoudnessTask(): ServerTask {
        val files = loudnessScheduler.currentFiles
        return ServerTask(
            id = "loudness",
            name = "Analyze music loudness",
            description = "Keeps the volume even between tracks. Runs when no stream is transcoding.",
            isRunning = files.isNotEmpty(),
            canStart = false,
            detail = describeFiles(files.map { File(it).name }),
            lastStartedAt = null,
        )
    }
}

/** Two of the tasks only start work of the libraries, and run as long as the [activity] has something of that kind. */
internal fun hasStartedWork(
    taskId: String,
    activity: List<ActivityTask>,
): Boolean {
    val kind = when (taskId) {
        "libraries" -> ActivityKind.SCAN
        "metadata" -> ActivityKind.METADATA
        else -> return false
    }
    return activity.any { it.kind == kind && it.state == ActivityState.RUNNING }
}

private fun describeFiles(names: List<String>): String? =
    when (names.size) {
        0 -> null
        1 -> names.single()
        2 -> "${names.first()} and 1 other file"
        else -> "${names.first()} and ${names.size - 1} other files"
    }

/**
 * Null when backups are turned off. The first one waits until the server has settled, and a failed one
 * isn't tried again at once.
 */
internal fun findBackupWait(
    interval: Duration,
    sinceLastBackup: Duration?,
    sinceLastAttempt: Duration?,
    sinceServerStart: Duration,
): Duration? {
    if (!interval.isPositive()) return null
    val untilDue = sinceLastBackup?.let { interval - it } ?: ZERO
    val untilAllowed = sinceLastAttempt?.let { 1.hours - it } ?: (10.minutes - sinceServerStart)
    return maxOf(untilDue, untilAllowed, ZERO)
}

private val changes = MutableStateFlow(0L)

/** Increased when any [ScheduledTask] has started or ended, also those of plugins, which come and go. */
internal val scheduledTaskChanges: StateFlow<Long> = changes.asStateFlow()

/** What a task did, for the history. */
internal class TaskReport {
    var done = 0
    var removed = 0

    /** Also without any numbers. */
    var isWorthTelling = false
}

/** How the last run of a task ended. */
internal class TaskRun(
    val startedAt: Instant,
    val finishedAt: Instant,
    val report: TaskReport,
    val problem: String?,
    val isRequested: Boolean,
)

/**
 * Doesn't depend on the clock, which can be corrected at any time.
 *
 * @param clock only for what users see.
 * @param findWait how long to wait from now on, null for never.
 */
internal class ScheduledTask(
    val id: String,
    val name: String,
    private val description: String,
    private val clock: Clock = Clock.System,
    private val timeSource: TimeSource = TimeSource.Monotonic,
    private val findWait: suspend (sinceLastStart: Duration?) -> Duration?,
    private val work: suspend TaskReport.(isRequested: Boolean) -> Unit,
) {
    private data class State(
        val isRunning: Boolean = false,
        val startedAt: Instant? = null,
        val start: TimeMark? = null,
        val duration: Duration? = null,
        val problem: String? = null,
    )

    private val logger = LoggerFactory.getLogger(ServerTasks::class.java)
    private val requests = Channel<Unit>(Channel.CONFLATED)

    @Volatile
    private var state = State()

    /** The channel is already empty before the task starts. */
    @Volatile
    private var isRequested = false

    val problem: String? get() = state.problem

    /** Null when it doesn't run. */
    val runningSince: Instant? get() = state.run { startedAt.takeIf { isRunning } }

    /** Null until it has run once. */
    @Volatile
    var lastRun: TaskRun? = null
        private set

    fun request() {
        if (state.isRunning) return
        isRequested = true
        requests.trySend(Unit)
    }

    suspend fun run() {
        while (true) {
            val wait = findNextWait()
            val isRequested = select {
                requests.onReceive { true }
                onTimeout((wait ?: MAX_WAIT).coerceIn(ZERO, MAX_WAIT)) { false }
            }
            if (isRequested || (wait != null && wait <= MAX_WAIT)) runNow(isRequested)
        }
    }

    private suspend fun findNextWait(): Duration? =
        try {
            findWait(state.start?.elapsedNow())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logger.warn("Failed to find out when to run the task '{}'", id, e)
            null
        }

    private suspend fun runNow(isRequested: Boolean) {
        val startedAt = clock.now()
        val start = timeSource.markNow()
        val previous = state
        state = previous.copy(isRunning = true, startedAt = startedAt, start = start)
        changes.update { it + 1 }
        this.isRequested = false
        val report = TaskReport()
        val problem = try {
            report.work(isRequested)
            null
        } catch (e: CancellationException) {
            // The plugin was stopped.
            state = previous
            changes.update { it + 1 }
            throw e
        } catch (e: Exception) {
            logger.error("The task '{}' failed", id, e)
            e.message ?: e.toString()
        }
        val duration = start.elapsedNow()
        lastRun = TaskRun(startedAt, startedAt + duration, report, problem, isRequested)
        state = State(startedAt = startedAt, start = start, duration = duration, problem = problem)
        changes.update { it + 1 }
    }

    /** @param hasStartedWork whether something that it has started isn't finished yet. */
    suspend fun toView(hasStartedWork: Boolean = false): ServerTask {
        val current = state
        return ServerTask(
            id = id,
            name = name,
            description = description,
            isRunning = current.isRunning || isRequested || hasStartedWork,
            canStart = true,
            lastStartedAt = current.startedAt,
            lastDuration = current.duration,
            problem = current.problem,
            nextStartAt = if (current.isRunning || hasStartedWork) null else findNextWait()?.let { clock.now() + it },
        )
    }
}
