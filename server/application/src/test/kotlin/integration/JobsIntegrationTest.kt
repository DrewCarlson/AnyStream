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

class JobsIntegrationTest : FunSpec({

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
