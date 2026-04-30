package anystream.client.api

import anystream.commands.JobId
import anystream.models.api.JobCountsView
import anystream.models.api.JobLogEntryView
import anystream.models.api.JobView
import anystream.models.api.ProgressSnapshotView
import io.ktor.client.request.get
import io.ktor.client.request.parameter
import io.ktor.client.request.post

class JobsApiClient(
    private val core: AnyStreamApiCore,
) {
    suspend fun recentJobs(limit: Int = 100): List<JobView> =
        core.http
            .get("/api/jobs") {
                parameter("limit", limit)
            }.bodyOrThrow()

    suspend fun runningJobs(): List<JobView> =
        core.http.get("/api/jobs/running").bodyOrThrow()

    suspend fun jobCounts(): JobCountsView =
        core.http.get("/api/jobs/counts").bodyOrThrow()

    suspend fun snapshot(): ProgressSnapshotView =
        core.http.get("/api/jobs/snapshot").bodyOrThrow()

    suspend fun jobLog(jobId: JobId): List<JobLogEntryView> =
        core.http.get("/api/jobs/${jobId.value}/log").bodyOrThrow()

    suspend fun cancel(jobId: JobId) {
        core.http.post("/api/jobs/${jobId.value}/cancel").orThrow()
    }
}
