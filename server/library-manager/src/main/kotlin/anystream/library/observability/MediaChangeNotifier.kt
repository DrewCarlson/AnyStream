package anystream.library.observability

import anystream.di.ServerScope
import anystream.models.LibraryId
import anystream.models.api.Notification
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Coalesces fine-grained per-item add/remove signals into a coarse
 * [Notification.MediaChanged] pulse per library. Producers (Enricher's
 * "first ready" tail, MediaFileScanner's deletion path) call into this
 * notifier instead of emitting per-item signals on the wire.
 *
 * Pulses are debounced: every change schedules a flush within
 * [DEBOUNCE_MS]; further changes for the same library before the flush
 * fires fold into the pending count. Net effect for a 5,000-item scan:
 * a handful of pulses per library, each carrying the accumulated counts.
 */
@SingleIn(ServerScope::class)
@Inject
class MediaChangeNotifier(
    private val bus: NotificationBus,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val mutex = Mutex()
    private val pending = HashMap<LibraryId, PendingDelta>()

    suspend fun itemAdded(libraryId: LibraryId) {
        mutex.withLock {
            val current = pending.getOrPut(libraryId) { PendingDelta() }
            current.added += 1
            scheduleFlushIfNeeded(libraryId, current)
        }
    }

    suspend fun itemRemoved(libraryId: LibraryId) {
        mutex.withLock {
            val current = pending.getOrPut(libraryId) { PendingDelta() }
            current.removed += 1
            scheduleFlushIfNeeded(libraryId, current)
        }
    }

    private fun scheduleFlushIfNeeded(libraryId: LibraryId, current: PendingDelta) {
        if (current.scheduled) return
        current.scheduled = true
        scope.launch {
            delay(DEBOUNCE_MS)
            flush(libraryId)
        }
    }

    private suspend fun flush(libraryId: LibraryId) {
        val delta = mutex.withLock { pending.remove(libraryId) } ?: return
        if (delta.added == 0 && delta.removed == 0) return
        bus.emit(
            Notification.MediaChanged(
                libraryId = libraryId,
                addedCount = delta.added,
                removedCount = delta.removed,
            ),
        )
    }

    private class PendingDelta {
        var added: Int = 0
        var removed: Int = 0
        var scheduled: Boolean = false
    }

    private companion object {
        const val DEBOUNCE_MS = 1_500L
    }
}
