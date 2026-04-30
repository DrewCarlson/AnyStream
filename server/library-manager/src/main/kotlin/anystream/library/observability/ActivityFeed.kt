package anystream.library.observability

import anystream.commands.LifecycleEvent
import anystream.di.ServerScope
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobQueueEvent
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
) {
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Live merged feed. `shareIn` with [SharingStarted.Eagerly] subscribes to
     * both upstream flows the moment this class is constructed, so callers
     * that subscribe later still observe events emitted after their
     * subscription (replay = 0).
     */
    val events: SharedFlow<ActivityEvent> =
        merge(
            jobQueue.events.map<JobQueueEvent, ActivityEvent> { ActivityEvent.JobQueue(it) },
            lifecyclePublisher.events.map<LifecycleEvent, ActivityEvent> { ActivityEvent.Lifecycle(it) },
        ).shareIn(scope, started = SharingStarted.Eagerly, replay = 0)
}

/**
 * Variant carrier for the merged observability stream. Keeps both event
 * types in one channel without erasing their identity.
 */
sealed interface ActivityEvent {
    /** A [LifecycleEvent] emitted by a stage worker. */
    data class Lifecycle(val event: LifecycleEvent) : ActivityEvent

    /** A [JobQueueEvent] emitted by the [JobQueue]. */
    data class JobQueue(val event: JobQueueEvent) : ActivityEvent
}
