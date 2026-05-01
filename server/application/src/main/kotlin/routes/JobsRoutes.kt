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

import anystream.commands.JobId
import anystream.di.ServerScope
import anystream.library.jobs.JobDao
import anystream.library.jobs.JobLogEntry
import anystream.library.jobs.JobQueue
import anystream.library.jobs.JobRow
import anystream.library.observability.ActivityQueries
import anystream.library.observability.ProgressSnapshot
import anystream.models.Permission
import anystream.models.api.JobCountsView
import anystream.models.api.JobLogEntryView
import anystream.models.api.JobState
import anystream.models.api.JobView
import anystream.models.api.ProgressSnapshotView
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import io.ktor.http.HttpStatusCode.Companion.NotFound
import io.ktor.http.HttpStatusCode.Companion.OK
import io.ktor.http.HttpStatusCode.Companion.UnprocessableEntity
import io.ktor.server.auth.authenticate
import io.ktor.server.response.respond
import io.ktor.server.routing.*
import org.drewcarlson.ktor.permissions.withPermission
import anystream.library.jobs.JobState as DaoJobState

@SingleIn(ServerScope::class)
@ContributesIntoSet(
    scope = ServerScope::class,
    binding = binding<RoutingController>(),
)
@Inject
class JobsRoutes(
    private val activityQueries: ActivityQueries,
    private val jobDao: JobDao,
    private val jobQueue: JobQueue,
) : RoutingController {
    override fun init(parent: Route) {
        parent.route("/jobs") {
            authenticate {
                withPermission(Permission.ConfigureSystem) {
                    get { listRecent() }
                    get("/running") { listRunning() }
                    get("/counts") { counts() }
                    get("/snapshot") { snapshot() }

                    route("/{jobId}") {
                        get { getJob() }
                        get("/log") { jobLog() }
                        post("/cancel") { cancelJob() }
                    }
                }
            }
        }
    }

    private suspend fun RoutingContext.listRecent() {
        val limit = call.parameters["limit"]?.toIntOrNull()?.coerceIn(1, 500) ?: 100
        call.respond(activityQueries.recentJobs(limit).map(JobRow::toView))
    }

    private suspend fun RoutingContext.listRunning() {
        call.respond(activityQueries.runningJobs().map(JobRow::toView))
    }

    private suspend fun RoutingContext.counts() {
        val raw = activityQueries.jobCountsByState()
        val byStateStage = raw.entries.associate { (key, count) ->
            "${key.first.name}:${key.second.name}" to count
        }
        call.respond(JobCountsView(byStateStage))
    }

    private suspend fun RoutingContext.snapshot() {
        call.respond(activityQueries.snapshot().toView())
    }

    private suspend fun RoutingContext.getJob() {
        val jobId = parseJobId() ?: return
        val row = jobDao.get(jobId) ?: return call.respond(NotFound)
        call.respond(row.toView())
    }

    private suspend fun RoutingContext.jobLog() {
        val jobId = parseJobId() ?: return
        call.respond(activityQueries.jobLog(jobId).map(JobLogEntry::toView))
    }

    private suspend fun RoutingContext.cancelJob() {
        val jobId = parseJobId() ?: return
        jobQueue.cancel(jobId)
        call.respond(OK)
    }

    private suspend fun RoutingContext.parseJobId(): JobId? {
        val raw = call.parameters["jobId"]
        val parsed = raw?.toLongOrNull()
        if (parsed == null) {
            call.respond(UnprocessableEntity)
            return null
        }
        return JobId(parsed)
    }
}

internal fun JobRow.toView(): JobView =
    JobView(
        id = id.value,
        stage = stage,
        targetKind = targetKind.name,
        targetId = targetId,
        targetPath = targetPath,
        state = state.toView(),
        attemptCount = attemptCount,
        maxAttempts = maxAttempts,
        lastError = lastError,
        createdAt = createdAt,
        updatedAt = updatedAt,
        completedAt = completedAt,
        rootJobId = rootJobId?.value,
    )

internal fun JobLogEntry.toView(): JobLogEntryView =
    JobLogEntryView(
        at = at,
        event = event,
        detail = detail,
    )

internal fun ProgressSnapshot.toView(): ProgressSnapshotView =
    ProgressSnapshotView(
        activeJobCount = activeJobCount,
        pendingJobCount = pendingJobCount,
        recentlyCompletedJobs = recentlyCompletedJobs.map(JobRow::toView),
        mediaLinkLifecycleCounts = mediaLinkLifecycleCounts,
        perStageActiveCounts = perStageActiveCounts,
    )

internal fun DaoJobState.toView(): JobState =
    when (this) {
        DaoJobState.PENDING -> JobState.PENDING
        DaoJobState.RUNNING -> JobState.RUNNING
        DaoJobState.FAILED -> JobState.FAILED
        DaoJobState.DONE -> JobState.DONE
        DaoJobState.CANCELLED -> JobState.CANCELLED
    }
