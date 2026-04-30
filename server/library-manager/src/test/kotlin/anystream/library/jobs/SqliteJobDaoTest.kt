package anystream.library.jobs

import anystream.db.bindTestDatabase
import anystream.db.tables.references.JOB_LOG
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext

class SqliteJobDaoTest : FunSpec({

    val db: DSLContext by bindTestDatabase()
    lateinit var dao: SqliteJobDao

    beforeTest { dao = SqliteJobDao(db) }

    fun newRow(
        stage: Stage = Stage.DISCOVER,
        path: String = "/lib_a",
        targetId: String = "t1",
        nextAt: Long = 0,
        maxAttempts: Int = 5,
    ): NewJobRow = NewJobRow(
        stage = stage,
        targetKind = TargetKind.LIBRARY,
        targetId = targetId,
        targetPath = path,
        nextAttemptAt = nextAt,
        maxAttempts = maxAttempts,
    )

    fun jobLogCount(jobIdValue: Long): Int =
        db.selectCount()
            .from(JOB_LOG)
            .where(JOB_LOG.JOB_ID.eq(jobIdValue.toInt()))
            .fetchOne(0, Int::class.java) ?: 0

    test("enqueue + get round-trip") {
        val id = dao.enqueue(newRow(path = "/lib_a", targetId = "t1"))
        val row = dao.get(id)
        row.shouldNotBeNull()
        row.stage shouldBe Stage.DISCOVER
        row.targetKind shouldBe TargetKind.LIBRARY
        row.targetId shouldBe "t1"
        row.targetPath shouldBe "/lib_a"
        row.state shouldBe JobState.PENDING
        row.attemptCount shouldBe 0
        row.maxAttempts shouldBe 5
        row.shouldCancel shouldBe false
    }

    test("claim picks the eligible PENDING row, leaves later ones alone") {
        val now = 1_000L
        val a = dao.enqueue(newRow(path = "/lib_a", targetId = "a", nextAt = 500))
        val b = dao.enqueue(newRow(path = "/lib_a", targetId = "b", nextAt = 100))
        val c = dao.enqueue(newRow(path = "/lib_a", targetId = "c", nextAt = 5_000))

        val claimed = dao.claim(Stage.DISCOVER, "worker-1", now).shouldNotBeNull()
        claimed.row.id shouldBe b // earliest next_attempt_at wins
        claimed.row.state shouldBe JobState.RUNNING
        claimed.row.claimedBy shouldBe "worker-1"
        claimed.row.attemptCount shouldBe 1

        // a is still PENDING and eligible at now=1000
        dao.get(a)!!.state shouldBe JobState.PENDING
        // c's next_attempt_at is 5000 > now=1000 so it's not eligible
        dao.get(c)!!.state shouldBe JobState.PENDING

        val claimed2 = dao.claim(Stage.DISCOVER, "worker-1", now).shouldNotBeNull()
        claimed2.row.id shouldBe a

        val claimed3 = dao.claim(Stage.DISCOVER, "worker-1", now)
        claimed3.shouldBeNull() // c not eligible at now=1000
    }

    test("claim is atomic, back-to-back claims pick different rows") {
        val now = 1_000L
        val a = dao.enqueue(newRow(targetId = "a", nextAt = 100))
        val b = dao.enqueue(newRow(targetId = "b", nextAt = 200))

        val first = dao.claim(Stage.DISCOVER, "w", now).shouldNotBeNull()
        val second = dao.claim(Stage.DISCOVER, "w", now).shouldNotBeNull()
        first.row.id shouldNotBe second.row.id
        setOf(first.row.id, second.row.id) shouldBe setOf(a, b)
    }

    test("complete moves to DONE and writes a job_log") {
        val id = dao.enqueue(newRow())
        dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
        val before = jobLogCount(id.value)
        dao.complete(id, 200)
        val row = dao.get(id).shouldNotBeNull()
        row.state shouldBe JobState.DONE
        row.completedAt shouldBe 200L
        jobLogCount(id.value) shouldBe before + 1
    }

    test("fail with retries remaining re-queues to PENDING with backoff") {
        val id = dao.enqueue(newRow(maxAttempts = 3))
        dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
        dao.fail(id, "boom", now = 500)
        val row = dao.get(id).shouldNotBeNull()
        row.state shouldBe JobState.PENDING
        row.attemptCount shouldBe 1
        row.lastError shouldBe "boom"
        // First retry uses default backoff[0] = 30s = 30_000ms
        row.nextAttemptAt shouldBe 500 + 30_000L
        row.claimedAt.shouldBeNull()
        row.claimedBy.shouldBeNull()
    }

    test("fail with no retries remaining marks FAILED") {
        val id = dao.enqueue(newRow(maxAttempts = 1))
        dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
        // attempt_count is now 1; max=1 so the next fail is terminal
        dao.fail(id, "fatal", now = 500)
        val row = dao.get(id).shouldNotBeNull()
        row.state shouldBe JobState.FAILED
        row.lastError shouldBe "fatal"
        row.completedAt shouldBe 500L
    }

    test("cancel on PENDING marks CANCELLED") {
        val id = dao.enqueue(newRow())
        dao.cancel(id, 500)
        val row = dao.get(id).shouldNotBeNull()
        row.state shouldBe JobState.CANCELLED
        row.completedAt shouldBe 500L
    }

    test("cancel on RUNNING flips should_cancel") {
        val id = dao.enqueue(newRow())
        dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
        dao.cancel(id, 500)
        val row = dao.get(id).shouldNotBeNull()
        row.state shouldBe JobState.RUNNING
        row.shouldCancel shouldBe true
        dao.shouldCancel(id) shouldBe true
    }

    test("listByPathPrefix returns descendants of /lib_a/dir_b but not /lib_a/dir_c") {
        dao.enqueue(newRow(path = "/lib_a/dir_b", targetId = "x1"))
        dao.enqueue(newRow(path = "/lib_a/dir_b/file_y", targetId = "y1"))
        dao.enqueue(newRow(path = "/lib_a/dir_c", targetId = "z1"))
        dao.enqueue(newRow(path = "/lib_a/dir_c/file_w", targetId = "w1"))

        val results = dao.listByPathPrefix("/lib_a/dir_b")
        results shouldHaveSize 2
        results.map { it.targetId }.toSet() shouldBe setOf("x1", "y1")
    }

    test("listByTarget returns rows for the same target") {
        val a = dao.enqueue(newRow(targetId = "same"))
        dao.enqueue(newRow(targetId = "different"))
        val b = dao.enqueue(newRow(targetId = "same"))

        val rows = dao.listByTarget("LIBRARY", "same")
        rows.map { it.id }.toSet() shouldBe setOf(a, b)
    }

    test("heartbeat updates updated_at and writes a HEARTBEAT log") {
        val id = dao.enqueue(newRow())
        dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
        val logsBefore = jobLogCount(id.value)
        dao.heartbeat(id, 250)
        val row = dao.get(id).shouldNotBeNull()
        row.updatedAt shouldBe 250L
        jobLogCount(id.value) shouldBe logsBefore + 1
    }

    test("markShouldCancel sets the flag without changing state") {
        val id = dao.enqueue(newRow())
        dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
        dao.markShouldCancel(id, 500)
        dao.shouldCancel(id) shouldBe true
        dao.get(id)!!.state shouldBe JobState.RUNNING
    }

    test("concurrency: many workers calling claimNext each get a distinct row") {
        val total = 20
        repeat(total) { i ->
            dao.enqueue(newRow(targetId = "t$i", nextAt = i.toLong()))
        }

        val claimedIds = runBlocking {
            coroutineScope {
                (0 until total).map {
                    async { dao.claim(Stage.DISCOVER, "worker-$it", 1_000_000L) }
                }.map { it.await() }
            }
        }.filterNotNull().map { it.row.id }

        claimedIds.toSet().size shouldBe total
    }
})
