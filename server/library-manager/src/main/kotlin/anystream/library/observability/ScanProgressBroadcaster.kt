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
package anystream.library.observability

import anystream.commands.JobId
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobQueueEvent
import anystream.library.jobs.ScanState
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.consumeEach
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

/**
 * Watches [JobQueue.events] for terminal job transitions and emits
 * scan-level rollups so subscribers (the activity websocket) can update
 * progress lines and historical lists without polling.
 *
 * Per-scan throttling: every terminal job under a given scan triggers at
 * most one rollup query within [throttleMs]. The initial event arrives as
 * an immediate rollup; bursts (a fan-out completing thousands of children
 * in a tight window) coalesce into one update at the end of the window.
 *
 * When a scan transitions into a fully terminal [ScanState], it emits a
 * single [ActivityEvent.ScanCompleted] and then ignores further events
 * for that root.
 */
@SingleIn(ServerScope::class)
@Inject
class ScanProgressBroadcaster(
    private val jobQueue: JobQueue,
    private val jobDao: JobDao,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _events = MutableSharedFlow<ActivityEvent>(
        extraBufferCapacity = OUTGOING_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<ActivityEvent> = _events.asSharedFlow()

    /** Roots already terminal — we've emitted ScanCompleted and stop forwarding. */
    private val finalizedRoots = mutableSetOf<JobId>()

    /**
     * Per-root pending channel. Conflated so a burst of terminal events
     * collapses into one rollup query at the end of the throttle window.
     */
    private val pending: Channel<JobId> = Channel(
        capacity = INTAKE_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        scope.launch { ingest() }
        scope.launch { drain() }
    }

    private suspend fun ingest() {
        jobQueue.events.collect { event ->
            // Emit on EVERY state change (Enqueued/Claimed/Completed/Failed/
            // Cancelled). The frontend needs the scan to appear in its list
            // as soon as the root DISCOVER is enqueued — not only when a
            // child task terminates. Per-root throttling at flush time
            // keeps this from spamming subscribers.
            //
            // Dao reads can race with server/db shutdown during tests;
            // swallow failures, the worst case is a missed progress event.
            val row = runCatching { jobDao.get(event.jobId) }.getOrNull() ?: return@collect
            val rootId = row.rootJobId ?: return@collect
            if (finalizedRoots.contains(rootId)) return@collect
            // We don't care if the channel was just drained and a duplicate
            // slot is taken; the drain loop dedupes by re-querying the
            // database state at flush time.
            pending.trySend(rootId)
        }
    }

    private suspend fun drain() {
        // Per-root throttle map; we record the wall-clock millis of the
        // most recent emission and only fire again after [throttleMs].
        val lastEmitMs = mutableMapOf<JobId, Long>()
        pending.consumeEach { rootId ->
            if (finalizedRoots.contains(rootId)) return@consumeEach
            val now = System.currentTimeMillis()
            val last = lastEmitMs[rootId] ?: 0L
            val wait = (last + THROTTLE_MS) - now
            if (wait > 0) delay(wait)
            // Use the SQL-aggregate scanSummary path; we don't need to load
            // every descendant row to compute counts. Cuts the per-event cost
            // from O(jobs-in-scan) to a handful of indexed group-by queries.
            val summary = runCatching { jobDao.scanSummary(rootId) }
                .getOrNull() ?: return@consumeEach
            lastEmitMs[rootId] = System.currentTimeMillis()
            val isTerminal = summary.state in TERMINAL_SCAN_STATES
            if (isTerminal) {
                finalizedRoots += rootId
                _events.emit(ActivityEvent.ScanCompleted(rootId, summary))
            } else {
                _events.emit(ActivityEvent.ScanProgressUpdate(summary))
            }
        }
    }

    companion object {
        /** Per-scan throttle window. */
        private const val THROTTLE_MS = 250L

        /** Conflated channel buffer — drops oldest when overwhelmed. */
        private const val INTAKE_BUFFER = 128

        /** SharedFlow buffer for downstream subscribers. */
        private const val OUTGOING_BUFFER = 64

        private val TERMINAL_SCAN_STATES = setOf(
            ScanState.Completed,
            ScanState.Failed,
            ScanState.Cancelled,
            ScanState.Partial,
        )
    }
}
