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
package anystream.routes

import anystream.commands.LifecycleEvent
import anystream.commands.WorkerOutcome
import anystream.di.ServerScope
import anystream.library.jobs.JobQueueEvent
import anystream.library.observability.ActivityEvent
import anystream.library.observability.ActivityFeed
import anystream.models.Permission
import anystream.models.api.ActivityEventView
import anystream.models.api.PlaybackSessions
import anystream.models.api.ServerStats
import anystream.service.stats.ServerStatsService
import anystream.service.stream.StreamService
import anystream.util.extractUserSession
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.LoggerContext
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.Appender
import ch.qos.logback.core.AppenderBase
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.websocket.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.shareIn
import kotlinx.coroutines.isActive
import org.drewcarlson.ktor.permissions.withPermission
import org.slf4j.LoggerFactory
import kotlin.time.Duration.Companion.seconds

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class AdminRoutes(
    private val activityFeed: ActivityFeed,
    private val streamService: StreamService,
    private val serverStatsService: ServerStatsService,
    scope: CoroutineScope,
) : RoutingController {
    override fun init(parent: Route) {
        parent.apply {
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    route("/admin") {
                        get("/stats") {
                            call.respond(serverStatsService.snapshot())
                        }
                    }
                }
            }

            webSocket("/ws/admin/sessions") {
                wsSessions()
            }

            webSocket("/ws/admin/activity") {
                wsActivity()
            }

            webSocket("/ws/admin/logs") {
                wsLogs()
            }

            webSocket("/ws/admin/stats") {
                wsStats()
            }
        }
    }

    private val statsFlow = callbackFlow<ServerStats> {
        while (true) {
            trySend(serverStatsService.snapshot())
            delay(2.seconds)
        }
    }.shareIn(scope, SharingStarted.WhileSubscribed(5.seconds.inWholeMilliseconds), 1)

    private suspend fun DefaultWebSocketServerSession.wsStats() {
        val session = checkNotNull(extractUserSession())
        check(Permission.check(Permission.ConfigureSystem, session.permissions))
        statsFlow.collect { sendSerialized(it) }
    }

    private val sessionsFlow = callbackFlow<PlaybackSessions> {
        while (true) {
            trySend(streamService.getPlaybackSessions())
            delay(2.seconds)
        }
    }.distinctUntilChanged()
        .shareIn(scope, SharingStarted.WhileSubscribed(), 1)

    private suspend fun DefaultWebSocketServerSession.wsSessions() {
        val session = checkNotNull(extractUserSession())
        check(Permission.check(Permission.ConfigureSystem, session.permissions))
        sessionsFlow.collect { response -> sendSerialized(response) }
    }

    private suspend fun DefaultWebSocketServerSession.wsActivity() {
        val session = checkNotNull(extractUserSession())
        check(Permission.check(Permission.ConfigureSystem, session.permissions))
        activityFeed.events.collect { event -> sendSerialized(event.toView()) }
    }

    private suspend fun DefaultWebSocketServerSession.wsLogs() {
        val session = checkNotNull(extractUserSession())
        check(Permission.check(Permission.ConfigureSystem, session.permissions))
        val context = LoggerFactory.getILoggerFactory() as LoggerContext
        val appender = createAppender { message ->
            if (isActive) outgoing.trySend(Frame.Text(message))
        }
        appender.context = context
        appender.start()
        val root = context.getLogger(Logger.ROOT_LOGGER_NAME)
        root.addAppender(appender)
        while (isActive) {
            delay(100)
        }
        root.detachAppender(appender)
        close()
    }
}

private fun createAppender(callback: (String) -> Unit): Appender<ILoggingEvent> {
    return object : AppenderBase<ILoggingEvent>() {
        override fun append(event: ILoggingEvent) {
            callback(
                buildString {
                    append(event.level.levelStr)
                    append(" : ")
                    append(event.timeStamp)
                    append(" : ")
                    event.markerList
                        ?.forEach { marker ->
                            append("[")
                            append(marker.name)
                            append("]")
                        }?.also { append(" : ") }
                    append(event.message)
                },
            )
        }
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
