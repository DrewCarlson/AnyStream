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
package anystream.integration

import anystream.models.api.JobCountsView
import anystream.models.api.JobView
import anystream.models.api.ProgressSnapshotView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.ktor.client.call.body
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val MEMENTO_LAYOUT =
    """
    /media
    └── [Movies]/Memento (2000)/Memento (2000).mkv
    """.trimIndent()

private suspend fun IntegrationTestScope.pollJobs(session: String): List<JobView> {
    val deadline = TimeSource.Monotonic.markNow() + 5.seconds
    while (deadline.hasNotPassedNow()) {
        val rows = client.get("/api/jobs") { withSession(session) }.body<List<JobView>>()
        if (rows.isNotEmpty()) return rows
        delay(100.milliseconds)
    }
    return emptyList()
}

class JobsIntegrationTest :
    FunSpec({

        test("GET /api/jobs returns rows after the bootstrap enqueues a discover") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                val rows = pollJobs(session)
                check(rows.isNotEmpty()) { "expected at least one job row from library bootstrap" }
            }
        }

        test("GET /api/jobs/snapshot returns a ProgressSnapshotView") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                val response = client.get("/api/jobs/snapshot") { withSession(session) }
                response.status shouldBe HttpStatusCode.OK
                response.body<ProgressSnapshotView>()
            }
        }

        test("GET /api/jobs/counts returns the byStateStage map") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                val response = client.get("/api/jobs/counts") { withSession(session) }
                response.status shouldBe HttpStatusCode.OK
                response.body<JobCountsView>()
            }
        }

        test("POST /api/jobs/{id}/cancel responds OK for a known id") {
            integrationTest(libraryFileTree = MEMENTO_LAYOUT) {
                val session = signupAdmin()
                val rows = pollJobs(session)
                check(rows.isNotEmpty()) { "no jobs to cancel" }
                val id = rows.first().id
                val cancel = client.post("/api/jobs/$id/cancel") { withSession(session) }
                cancel.status shouldBe HttpStatusCode.OK
            }
        }
    })
