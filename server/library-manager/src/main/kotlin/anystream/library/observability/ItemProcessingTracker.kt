package anystream.library.observability

import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobQueueEvent
import anystream.library.jobs.JobState
import anystream.library.jobs.TargetKind
import anystream.models.MetadataId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Tracks per-metadata processing windows: emits
 * [Notification.MediaProcessingStarted] when the first METADATA-targeted
 * job for an id begins running, and [Notification.MediaProcessingEnded]
 * when no in-flight jobs remain. Image changes are emitted as one-shot
 * [Notification.MediaImageChanged] notifications by [anystream.library.workers.ImageFetcher]
 * directly; this class only owns the start/end bracket.
 */
@SingleIn(ServerScope::class)
@Inject
class ItemProcessingTracker(
    private val jobQueue: JobQueue,
    private val jobDao: JobDao,
    private val bus: NotificationBus,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val activeJobsByItem = ConcurrentHashMap<MetadataId, MutableSet<Long>>()
    private val mutex = Mutex()

    init {
        scope.launch { observe() }
    }

    private suspend fun observe() {
        jobQueue.events.collect { event ->
            handle(event)
        }
    }

    private suspend fun handle(event: JobQueueEvent) {
        val row = runCatching { jobDao.get(event.jobId) }.getOrNull() ?: return
        if (row.targetKind != TargetKind.METADATA) return
        val itemId = MetadataId(row.targetId)

        val terminal = row.state in TERMINAL_STATES
        val started = row.state == JobState.RUNNING

        if (started) {
            val firstForItem = mutex.withLock {
                val set = activeJobsByItem.getOrPut(itemId) { mutableSetOf() }
                set.add(event.jobId.value).also { /* discard */ }
                set.size == 1
            }
            if (firstForItem) bus.emit(Notification.MediaProcessingStarted(itemId))
        } else if (terminal) {
            val lastForItem = mutex.withLock {
                val set = activeJobsByItem[itemId] ?: return@withLock false
                set.remove(event.jobId.value)
                if (set.isEmpty()) {
                    activeJobsByItem.remove(itemId)
                    true
                } else {
                    false
                }
            }
            if (lastForItem) bus.emit(Notification.MediaProcessingEnded(itemId))
        }
    }

    private companion object {
        val TERMINAL_STATES = setOf(JobState.DONE, JobState.FAILED, JobState.CANCELLED)
    }
}
