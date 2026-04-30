package anystream.client.api

import anystream.commands.JobId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpMethod
import io.ktor.http.fullPath

class JobsApiClientTest : FunSpec({
    test("recentJobs sends GET /api/jobs with limit") {
        val (core, engine) = fakeCore { _ -> respondJson("[]") }
        val client = JobsApiClient(core)

        val result = client.recentJobs(limit = 25)

        result shouldHaveSize 0
        engine.requestHistory shouldHaveSize 1
        engine.requestHistory[0].method shouldBe HttpMethod.Get
        engine.requestHistory[0].url.fullPath shouldBe "/api/jobs?limit=25"
    }

    test("runningJobs sends GET /api/jobs/running") {
        val (core, engine) = fakeCore { _ -> respondJson("[]") }
        val client = JobsApiClient(core)

        client.runningJobs()

        engine.requestHistory[0].method shouldBe HttpMethod.Get
        engine.requestHistory[0].url.fullPath shouldBe "/api/jobs/running"
    }

    test("jobCounts sends GET /api/jobs/counts") {
        val (core, engine) = fakeCore { _ -> respondJson("""{"byStateStage":{}}""") }
        val client = JobsApiClient(core)

        client.jobCounts()

        engine.requestHistory[0].url.fullPath shouldBe "/api/jobs/counts"
    }

    test("snapshot sends GET /api/jobs/snapshot") {
        val payload = """
            {
              "activeJobCount": 0,
              "pendingJobCount": 0,
              "recentlyCompletedJobs": [],
              "mediaLinkLifecycleCounts": {},
              "perStageActiveCounts": {}
            }
        """.trimIndent()
        val (core, engine) = fakeCore { _ -> respondJson(payload) }
        val client = JobsApiClient(core)

        client.snapshot()

        engine.requestHistory[0].url.fullPath shouldBe "/api/jobs/snapshot"
    }

    test("jobLog sends GET /api/jobs/{id}/log") {
        val (core, engine) = fakeCore { _ -> respondJson("[]") }
        val client = JobsApiClient(core)

        client.jobLog(JobId(42))

        engine.requestHistory[0].url.fullPath shouldBe "/api/jobs/42/log"
    }

    test("cancel sends POST /api/jobs/{id}/cancel") {
        val (core, engine) = fakeCore { _ -> respondJson("{}") }
        val client = JobsApiClient(core)

        client.cancel(JobId(7))

        engine.requestHistory[0].method shouldBe HttpMethod.Post
        engine.requestHistory[0].url.fullPath shouldBe "/api/jobs/7/cancel"
    }
})
