package anystream.library.observability

import anystream.di.ServerScope
import anystream.library.jobs.FolderActivitySnapshot
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.models.DirectoryId
import anystream.models.LibraryId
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
 * Per-folder rollup stream. Replaces the per-job event broadcast for the UI:
 * the activity surface groups by `(library, directory)` and re-renders from
 * a coalesced [FolderActivitySnapshot] instead of every single
 * `JobQueueEvent`.
 *
 * Throttling: every job event for a folder schedules at most one snapshot
 * recompute within [THROTTLE_MS]. Bursts (a 5,000-job scan ticking through
 * stages) collapse to a small steady stream of snapshots per folder.
 */
@SingleIn(ServerScope::class)
@Inject
class FolderActivityTracker(
    private val jobQueue: JobQueue,
    private val jobDao: JobDao,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _events = MutableSharedFlow<FolderActivitySnapshot>(
        extraBufferCapacity = OUTGOING_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<FolderActivitySnapshot> = _events.asSharedFlow()

    /**
     * Conflated channel keyed by `(libraryId, directoryId)`. We don't care
     * how many events for the same folder pile up; the drain loop reads
     * the latest snapshot from the dao on flush so we always emit the
     * up-to-date rollup.
     */
    private val pending: Channel<Pair<LibraryId, DirectoryId>> = Channel(
        capacity = INTAKE_BUFFER,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        scope.launch { ingest() }
        scope.launch { drain() }
    }

    private suspend fun ingest() {
        jobQueue.events.collect { event ->
            // Lookup the row's scope. Reads can race shutdown during tests;
            // swallow failures, the worst case is a missed snapshot.
            val row = runCatching { jobDao.get(event.jobId) }.getOrNull() ?: return@collect
            pending.trySend(row.libraryId to row.directoryId)
        }
    }

    private suspend fun drain() {
        val lastEmitMs = HashMap<Pair<LibraryId, DirectoryId>, Long>()
        pending.consumeEach { folder ->
            val now = System.currentTimeMillis()
            val last = lastEmitMs[folder] ?: 0L
            val wait = (last + THROTTLE_MS) - now
            if (wait > 0) delay(wait)
            val snapshot = runCatching { jobDao.folderActivity(folder.first, folder.second) }
                .getOrNull() ?: return@consumeEach
            lastEmitMs[folder] = System.currentTimeMillis()
            _events.emit(snapshot)
        }
    }

    companion object {
        /** Per-folder throttle window. Bursts coalesce to one snapshot. */
        private const val THROTTLE_MS = 500L

        /** Conflated channel buffer. */
        private const val INTAKE_BUFFER = 256

        /** SharedFlow buffer for downstream subscribers. */
        private const val OUTGOING_BUFFER = 64
    }
}
