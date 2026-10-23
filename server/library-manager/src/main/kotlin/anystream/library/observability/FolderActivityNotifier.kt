package anystream.library.observability

import anystream.di.ServerScope
import anystream.library.jobs.FolderActivitySnapshot
import anystream.models.api.Notification
import anystream.models.api.StageProgressUpdate
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Bridges [FolderActivityTracker] snapshots onto the [NotificationBus] as
 * [Notification.FolderActivity] events. Lives as its own class (rather than
 * inside the tracker) so the tracker stays a pure data-shape primitive and
 * the wire mapping is testable in isolation.
 */
@SingleIn(ServerScope::class)
@Inject
class FolderActivityNotifier(
    private val tracker: FolderActivityTracker,
    private val bus: NotificationBus,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        scope.launch { observe() }
    }

    private suspend fun observe() {
        tracker.events.collect { snapshot ->
            bus.emit(snapshot.toNotification())
        }
    }
}

internal fun FolderActivitySnapshot.toNotification(): Notification.FolderActivity =
    Notification.FolderActivity(
        libraryId = libraryId,
        directoryId = directoryId,
        totalJobs = totalJobs,
        pendingCount = pendingCount,
        runningCount = runningCount,
        doneCount = doneCount,
        failedCount = failedCount,
        cancelledCount = cancelledCount,
        perStageProgress = perStageProgress.mapValues { (_, p) ->
            StageProgressUpdate(total = p.total, done = p.done, running = p.running)
        },
        dominantStage = dominantStage,
        active = active,
        lastActivityAt = lastActivityAt,
        itemsCount = itemsCount,
        unmatchedCount = unmatchedCount,
        brokenCount = brokenCount,
        lastScanCompletedAt = lastScanCompletedAt,
    )
