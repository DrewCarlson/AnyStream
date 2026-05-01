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
import anystream.commands.LifecycleEvent
import anystream.di.ServerScope
import anystream.library.jobs.ItemSummaryRow
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobQueueEvent
import anystream.library.jobs.JobRow
import anystream.library.jobs.ScanSummaryRow
import anystream.library.workers.LifecyclePublisher
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.shareIn

/**
 * Unified observability surface that merges the [LifecyclePublisher] and
 * [JobQueue] event streams into one [SharedFlow] of [ActivityEvent].
 *
 * **Event sources.** Each emission corresponds to either a `MediaLink`
 * lifecycle transition emitted by a worker ([LifecycleEvent]) or a
 * [JobQueueEvent] emitted by the [JobQueue] on every state mutation.
 *
 * **Replay semantics.** `replay = 0`: subscribers only observe events
 * emitted after they subscribe. Tests should use
 * [kotlinx.coroutines.flow.onSubscription] to await collector readiness
 * before triggering the events under test.
 *
 * **Admin UI hook (plan §2.11).** `server/application` will subscribe to
 * [events] from a websocket handler and serialize each frame to the client.
 */
@SingleIn(ServerScope::class)
@Inject
class ActivityFeed(
    lifecyclePublisher: LifecyclePublisher,
    jobQueue: JobQueue,
    scanProgressBroadcaster: ScanProgressBroadcaster,
    itemUpdateBroadcaster: ItemUpdateBroadcaster,
    taskUpdateBroadcaster: TaskUpdateBroadcaster,
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Live merged feed. `shareIn` with [SharingStarted.Eagerly] subscribes to
     * the upstream flows the moment this class is constructed, so callers
     * that subscribe later still observe events emitted after their
     * subscription (replay = 0).
     */
    val events: SharedFlow<ActivityEvent> =
        merge(
            jobQueue.events.map<JobQueueEvent, ActivityEvent> { ActivityEvent.JobQueue(it) },
            lifecyclePublisher.events.map<LifecycleEvent, ActivityEvent> { ActivityEvent.Lifecycle(it) },
            scanProgressBroadcaster.events,
            itemUpdateBroadcaster.events,
            taskUpdateBroadcaster.events,
        ).shareIn(scope, started = SharingStarted.Eagerly, replay = 0)
}

/**
 * Variant carrier for the merged observability stream. Keeps both event
 * types in one channel without erasing their identity.
 */
sealed interface ActivityEvent {
    /** A [LifecycleEvent] emitted by a stage worker. */
    data class Lifecycle(
        val event: LifecycleEvent,
    ) : ActivityEvent

    /** A [JobQueueEvent] emitted by the [JobQueue]. */
    data class JobQueue(
        val event: JobQueueEvent,
    ) : ActivityEvent

    /**
     * A scan's descendant counts changed. Subscribers can refresh their
     * sidebar progress line / Scan row from [summary] without re-fetching.
     */
    data class ScanProgressUpdate(
        val summary: ScanSummaryRow,
    ) : ActivityEvent

    /**
     * A scan reached a fully terminal state. Subscribers should drop the
     * scan from any "active" UI (sidebar) and refresh the historical Scans
     * list to show the final status.
     */
    data class ScanCompleted(
        val rootJobId: JobId,
        val summary: ScanSummaryRow,
    ) : ActivityEvent

    /**
     * A media link's lifecycle changed. Subscribers can upsert the row
     * directly into the Items list without a refetch.
     */
    data class ItemUpdated(
        val summary: ItemSummaryRow,
    ) : ActivityEvent

    /**
     * A task's state changed. Subscribers can upsert the row directly into
     * the Tasks list without a refetch.
     */
    data class TaskUpdated(
        val task: JobRow,
    ) : ActivityEvent
}
