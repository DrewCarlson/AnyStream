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
package anystream.activity

import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.models.Permission
import anystream.models.api.ActivityItem
import anystream.models.api.ActivitySnapshot
import anystream.models.api.ActivityTask
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.slf4j.LoggerFactory
import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeSource

/** Between two snapshots. */
private val MIN_INTERVAL = 1.seconds
private val RETRY_INTERVAL = 30.seconds
private val MIN_ATTENTION_INTERVAL = 5.seconds

/** Files can also be removed without any work. */
private val MAX_ATTENTION_INTERVAL = 5.minutes

/** Combines everything the server works on. Clients only have to draw the [snapshot], see [SteadyTasks]. */
@SingleIn(ServerScope::class)
class ActivityCenter internal constructor(
    private val sources: Set<ActivitySource>,
    private val pause: StateFlow<PauseState>,
    private val historyChangedAt: StateFlow<Instant?>,
    private val problemChanges: Flow<Unit>,
    private val findAttention: suspend () -> Attention,
    scope: CoroutineScope,
    private val clock: Clock,
    timeSource: TimeSource,
) {
    @Inject
    constructor(
        sources: Set<ActivitySource>,
        backgroundSource: BackgroundSource,
        // It has to exist to add something.
        @Suppress("unused") workHistory: WorkHistory,
        pause: BackgroundPause,
        history: ActivityHistory,
        jobDao: JobDao,
        runQueries: RunQueries,
        scope: CoroutineScope,
    ) : this(
        sources = sources + backgroundSource,
        pause = pause.state,
        historyChangedAt = history.changedAt,
        problemChanges = jobDao.activityChanges.map {},
        findAttention = runQueries::findAttention,
        scope = scope,
        clock = Clock.System,
        timeSource = TimeSource.Monotonic,
    )

    private val logger = LoggerFactory.getLogger(this::class.java)
    private val start = timeSource.markNow()
    private val steadyTasks = SteadyTasks()
    private val tasks = ConcurrentHashMap<ActivitySource, List<ActivityTask>>()
    private val wakeups = Channel<Unit>(Channel.CONFLATED)
    private val current = MutableStateFlow(ActivitySnapshot(revision = 1))

    @Volatile
    private var attention = Attention()

    /** For everybody who may see everything, others get their part of it with [visibleTo]. */
    val snapshot: StateFlow<ActivitySnapshot> = current.asStateFlow()

    init {
        sources.forEach { source -> scope.launch { collect(source) } }
        scope.launch { pause.collect { wakeups.trySend(Unit) } }
        scope.launch { historyChangedAt.collect { wakeups.trySend(Unit) } }
        scope.launch { watchAttention() }
        scope.launch { publish() }
    }

    /** Returns false when there is no such task, or it can't be cancelled. */
    suspend fun cancel(taskId: String): Boolean {
        val result = sources.firstNotNullOfOrNull { it.cancel(taskId) } ?: return false
        if (result == CancelResult.ALL) synchronized(steadyTasks) { steadyTasks.cancel(taskId) }
        wakeups.trySend(Unit)
        return true
    }

    /** Returns false when there is no such task, or it doesn't wait for another attempt. */
    suspend fun retry(taskId: String): Boolean = sources.any { it.retry(taskId) }

    /** Null when there is no such task, or it isn't about files or titles. */
    suspend fun findItems(taskId: String): List<ActivityItem>? = sources.firstNotNullOfOrNull { it.findItems(taskId) }?.inOrder()

    private suspend fun collect(source: ActivitySource) =
        source.tasks
            .retryWhen { cause, _ ->
                logger.error("Failed to find out what {} is doing", source::class.simpleName, cause)
                emit(emptyList())
                delay(RETRY_INTERVAL)
                true
            }.collect { found ->
                // Together, so that no snapshot shows one without the other.
                synchronized(steadyTasks) {
                    val ended = tasks[source].orEmpty().map { it.id } - found.map { it.id }.toSet()
                    ended.filter { source.hasStopped(it) }.forEach { steadyTasks.stop(it) }
                    tasks[source] = found
                }
                wakeups.trySend(Unit)
            }

    private suspend fun watchAttention() {
        val regularly = flow {
            while (true) {
                emit(Unit)
                delay(MAX_ATTENTION_INTERVAL)
            }
        }
        merge(problemChanges, regularly).conflate().collect {
            try {
                attention = findAttention()
                wakeups.trySend(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logger.warn("Failed to count the files that need attention", e)
            }
            delay(MIN_ATTENTION_INTERVAL)
        }
    }

    private suspend fun publish() {
        while (true) {
            val changesAt = update()
            delay(MIN_INTERVAL)
            if (changesAt == null) {
                wakeups.receive()
            } else {
                withTimeoutOrNull(changesAt - start.elapsedNow()) { wakeups.receive() }
            }
        }
    }

    /** Returns when the tasks change by themselves, null when they don't. */
    private fun update(): Duration? =
        synchronized(steadyTasks) {
            val shown = current.value
            val state = pause.value
            val found = attention
            val next = ActivitySnapshot(
                revision = shown.revision,
                tasks = steadyTasks.update(tasks.values.flatten(), start.elapsedNow(), clock.now()),
                attentionCount = found.count,
                attentionAt = found.newestAt,
                isPaused = state.isPaused,
                pausedUntil = state.until,
                historyAt = historyChangedAt.value,
            )
            if (next != shown) current.value = next.copy(revision = shown.revision + 1)
            steadyTasks.changesAt
        }
}

/** The part of it that a user with these [permissions] may see, null when that is nothing. */
internal fun ActivitySnapshot.visibleTo(permissions: Set<Permission>): ActivitySnapshot? =
    when {
        Permission.check(Permission.ConfigureSystem, permissions) -> this

        Permission.check(Permission.ManageCollection, permissions) -> copy(
            tasks = tasks.filter { isLibraryTask(it.id) },
            isPaused = false,
            pausedUntil = null,
            historyAt = null,
        )

        else -> null
    }

/** Whether it belongs to the libraries, so that everybody who manages these can cancel it and try it again. */
internal fun isLibraryTask(taskId: String): Boolean = taskId == METADATA_TASK || taskId.startsWith(SCAN_TASK_PREFIX)
