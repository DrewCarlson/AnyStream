package anystream.library.observability

import anystream.commands.JobId
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobQueueEvent
import anystream.library.jobs.JobTrigger
import anystream.library.jobs.OperationKind
import anystream.library.jobs.toOperationKind
import anystream.models.api.Notification
import anystream.models.api.OperationKindView
import anystream.models.api.TriggerView
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Bridges top-level operation lifecycle events onto [NotificationBus] as
 * [Notification.OperationStarted] / [Notification.OperationCompleted].
 *
 * "Operation" here means any root job — id == root_job_id — regardless of
 * the root's stage. So scans, manual metadata refreshes, image refetches,
 * and rematches all flow through the same notification shape.
 *
 * Per-task and per-stage progress is *not* republished here: the
 * [FolderActivityNotifier] handles realtime numbers as throttled
 * folder-level rollups. This notifier covers only the boundaries.
 *
 * Started fires on the root's first event. Completion is checked on every
 * job-queue event whose root we've announced; the operation summary tells
 * us when the whole tree is settled.
 */
@SingleIn(ServerScope::class)
@Inject
class OperationEventsNotifier(
    private val jobQueue: JobQueue,
    private val jobDao: JobDao,
    private val bus: NotificationBus,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Root job ids we've announced as started but not yet as completed. */
    private val openOperations = ConcurrentHashMap.newKeySet<Long>()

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
        val rootJobIdValue = (row.rootJobId ?: row.id).value

        // Started: only the root's own first event triggers. Descendant
        // enqueues don't open a new operation.
        if (row.id.value == rootJobIdValue && openOperations.add(rootJobIdValue)) {
            bus.emit(
                Notification.OperationStarted(
                    libraryId = row.libraryId,
                    directoryId = row.directoryId,
                    rootJobId = rootJobIdValue,
                    kind = row.stage.toOperationKind().toView(),
                    trigger = row.trigger.toView(),
                    startedAt = row.createdAt,
                ),
            )
        }

        // Completion: any event under an open operation can be the one that
        // tips the tree into a settled state. Fetch the rolled-up summary
        // and emit when completedAt becomes non-null.
        if (rootJobIdValue !in openOperations) return
        val summary = runCatching { jobDao.operationSummary(JobId(rootJobIdValue)) }.getOrNull() ?: return
        val completedAt = summary.completedAt ?: return
        if (!openOperations.remove(rootJobIdValue)) return
        bus.emit(
            Notification.OperationCompleted(
                libraryId = summary.libraryId,
                directoryId = summary.directoryId,
                rootJobId = rootJobIdValue,
                kind = summary.kind.toView(),
                trigger = summary.trigger.toView(),
                completedAt = completedAt,
                itemsAdded = summary.itemsAdded,
                itemsFailed = summary.itemsFailed,
                itemsSkipped = summary.itemsSkipped,
            ),
        )
    }
}

private fun OperationKind.toView(): OperationKindView = when (this) {
    OperationKind.SCAN -> OperationKindView.SCAN
    OperationKind.REFRESH_METADATA -> OperationKindView.REFRESH_METADATA
    OperationKind.REFETCH_IMAGES -> OperationKindView.REFETCH_IMAGES
    OperationKind.IDENTIFY -> OperationKindView.IDENTIFY
    OperationKind.OTHER -> OperationKindView.OTHER
}

private fun JobTrigger.toView(): TriggerView = when (this) {
    JobTrigger.MANUAL -> TriggerView.MANUAL
    JobTrigger.AUTO -> TriggerView.AUTO
}
