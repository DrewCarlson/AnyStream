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

    suspend fun runningJobs(): List<JobView> = core.http.get("/api/jobs/running").bodyOrThrow()

    suspend fun jobCounts(): JobCountsView = core.http.get("/api/jobs/counts").bodyOrThrow()

    suspend fun snapshot(): ProgressSnapshotView = core.http.get("/api/jobs/snapshot").bodyOrThrow()

    suspend fun get(jobId: JobId): JobView = core.http.get("/api/jobs/${jobId.value}").bodyOrThrow()

    suspend fun jobLog(jobId: JobId): List<JobLogEntryView> = core.http.get("/api/jobs/${jobId.value}/log").bodyOrThrow()

    suspend fun cancel(jobId: JobId) {
        core.http.post("/api/jobs/${jobId.value}/cancel").orThrow()
    }
}
