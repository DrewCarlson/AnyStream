package anystream.routes

import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.di.ServerScope
import anystream.library.jobs.JobQueueEvent
import anystream.library.observability.ActivityEvent
import anystream.library.observability.ActivityFeed
import anystream.models.Permission
import anystream.models.api.ActivityEventView
import anystream.service.stats.ServerStatsService
import anystream.util.extractUserSession
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import org.drewcarlson.ktor.permissions.withPermission

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AdminRoutes(
    private val activityFeed: ActivityFeed,
    private val serverStatsService: ServerStatsService,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            webSocket("/ws/admin/activity") {
                wsActivity()
            }
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    route("/admin") {
                        get("/stats") {
                            call.respond(serverStatsService.snapshot())
                        }
                    }
                }
            }
        }
    }
    private suspend fun DefaultWebSocketServerSession.wsActivity() {
        val session = checkNotNull(extractUserSession())
        check(Permission.check(Permission.ConfigureSystem, session.permissions))
        activityFeed.events.collect { event -> sendSerialized(event.toView()) }
    }

}

internal fun ActivityEvent.toView(): ActivityEventView =
    when (this) {
        is ActivityEvent.Lifecycle -> event.toView()
        is ActivityEvent.JobQueue -> event.toView()
        is ActivityEvent.ScanProgressUpdate -> ActivityEventView.ScanProgressUpdate(summary.toView())
        is ActivityEvent.ScanCompleted -> ActivityEventView.ScanCompleted(rootJobId.value, summary.toView())
        is ActivityEvent.ItemUpdated -> ActivityEventView.ItemUpdated(summary.toView(emptyMap()))
        is ActivityEvent.TaskUpdated -> ActivityEventView.TaskUpdated(task.toView())
    }

private fun LifecycleEvent.toView(): ActivityEventView.Lifecycle =
    when (this) {
        is LifecycleEvent.Discovered -> ActivityEventView.Lifecycle.Discovered(mediaLinkId)

        is LifecycleEvent.Identified -> ActivityEventView.Lifecycle.Identified(mediaLinkId, metadataId)

        is LifecycleEvent.Analyzed -> ActivityEventView.Lifecycle.Analyzed(mediaLinkId)

        is LifecycleEvent.Enriched -> ActivityEventView.Lifecycle.Enriched(mediaLinkId)

        is LifecycleEvent.Refreshed -> ActivityEventView.Lifecycle.Refreshed(mediaLinkId)

        is LifecycleEvent.IdentifyFailed -> ActivityEventView.Lifecycle.IdentifyFailed(
            mediaLinkId = mediaLinkId,
            failureKind = failure.kindLabel(),
            failureDetail = failure.detail(),
        )

        is LifecycleEvent.FailedAtStage -> ActivityEventView.Lifecycle.FailedAtStage(
            mediaLinkId = mediaLinkId,
            stage = stage,
            failureKind = failure.kindLabel(),
            failureDetail = failure.detail(),
        )
    }

private fun JobQueueEvent.toView(): ActivityEventView.JobQueue =
    when (this) {
        is JobQueueEvent.Enqueued -> ActivityEventView.JobQueue.Enqueued(jobId.value, stage)
        is JobQueueEvent.Claimed -> ActivityEventView.JobQueue.Claimed(jobId.value, workerId)
        is JobQueueEvent.Completed -> ActivityEventView.JobQueue.Completed(jobId.value)
        is JobQueueEvent.Failed -> ActivityEventView.JobQueue.Failed(jobId.value, error)
        is JobQueueEvent.Cancelled -> ActivityEventView.JobQueue.Cancelled(jobId.value)
    }

private fun WorkerOutcome.Failure.kindLabel(): String =
    when (this) {
        is WorkerOutcome.Failure.NoLibraryForTarget -> "NoLibraryForTarget"
        is WorkerOutcome.Failure.NoProcessorForMediaKind -> "NoProcessorForMediaKind"
        is WorkerOutcome.Failure.UnsupportedMediaKind -> "UnsupportedMediaKind"
        is WorkerOutcome.Failure.ProviderFailure -> "ProviderFailure"
        is WorkerOutcome.Failure.ParserFailure -> "ParserFailure"
        is WorkerOutcome.Failure.IoFailure -> "IoFailure"
        is WorkerOutcome.Failure.DatabaseFailure -> "DatabaseFailure"
        is WorkerOutcome.Failure.Cancelled -> "Cancelled"
    }

private fun WorkerOutcome.Failure.detail(): String? =
    when (this) {
        is WorkerOutcome.Failure.ProviderFailure -> providerId
        is WorkerOutcome.Failure.ParserFailure -> reason
        is WorkerOutcome.Failure.IoFailure -> message
        is WorkerOutcome.Failure.DatabaseFailure -> message
        is WorkerOutcome.Failure.Cancelled -> byJobId?.value?.toString()
        else -> null
    }
