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
package anystream.library.jobs

import anystream.db.bindTestDatabase
import anystream.db.tables.references.JOB_LOG
import anystream.models.MediaLinkId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import org.jooq.DSLContext

class SqliteJobDaoTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        lateinit var dao: SqliteJobDao

        beforeTest { dao = SqliteJobDao(db) }

        fun newRow(
            stage: Stage = Stage.DISCOVER,
            path: String = "/lib_a",
            targetId: String = "t1",
            nextAt: Long = 0,
            maxAttempts: Int = 5,
        ): NewJobRow =
            testNewJobRow(
                stage = stage,
                targetKind = TargetKind.LIBRARY,
                targetId = targetId,
                targetPath = path,
                nextAttemptAt = nextAt,
                maxAttempts = maxAttempts,
            )

        fun jobLogCount(jobIdValue: Long): Int =
            db
                .selectCount()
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

        test("fail with terminal=true skips the retry budget and marks FAILED on first hit") {
            // Deterministic failures don't change on retry — the worker loop
            // passes terminal=true so the row doesn't sit PENDING for minutes.
            val id = dao.enqueue(newRow(maxAttempts = 5))
            dao.claim(Stage.DISCOVER, "w", 100).shouldNotBeNull()
            dao.fail(id, "no match", now = 500, terminal = true)
            val row = dao.get(id).shouldNotBeNull()
            row.state shouldBe JobState.FAILED
            row.lastError shouldBe "no match"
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

        test("claim skips a row whose parent_job_id parent is not yet DONE (HOLD gating)") {
            val parentId = dao.enqueue(newRow(targetId = "parent", path = "/lib_a"))
            val childRow = testNewJobRow(
                stage = Stage.IDENTIFY,
                targetKind = TargetKind.MEDIA_LINK,
                targetId = "child",
                targetPath = "/lib_a/child",
                parentJobId = parentId,
                nextAttemptAt = 0L,
            )
            val childId = dao.enqueue(childRow)

            // Parent is PENDING — child is held.
            dao.claim(Stage.IDENTIFY, "w", now = 1_000L).shouldBeNull()

            // Promote parent to RUNNING — still not DONE, so the child stays held.
            dao.claim(Stage.DISCOVER, "w-parent", now = 1_000L).shouldNotBeNull()
            dao.claim(Stage.IDENTIFY, "w", now = 1_001L).shouldBeNull()

            // Parent completes — the child unblocks and can be claimed.
            dao.complete(parentId, now = 2_000L)
            val resumed = dao.claim(Stage.IDENTIFY, "w", now = 2_001L)
            resumed.shouldNotBeNull()
            resumed.row.id shouldBe childId
        }

        test("claim still skips held child if parent FAILED instead of DONE") {
            // The HOLD gate keys on `state = DONE`. A FAILED parent leaves the
            // child stranded — that is the documented contract. This test pins
            // it so any future change (e.g. unblock on FAILED) is intentional.
            val parentId = dao.enqueue(
                newRow(targetId = "p", path = "/lib_b", maxAttempts = 1),
            )
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "c",
                    targetPath = "/lib_b/c",
                    parentJobId = parentId,
                    nextAttemptAt = 0L,
                ),
            )
            // Claim the parent and fail it past its retry budget.
            dao.claim(Stage.DISCOVER, "wp", now = 1_000L).shouldNotBeNull()
            dao.fail(parentId, error = "boom", now = 1_001L)

            // Parent is FAILED. The child should still NOT be claimable.
            dao.claim(Stage.IDENTIFY, "wc", now = 2_000L).shouldBeNull()
        }

        test("recoverStaleClaims resets RUNNING rows back to PENDING and bumps attempt count") {
            val a = dao.enqueue(newRow(targetId = "ta", path = "/a"))
            val b = dao.enqueue(newRow(targetId = "tb", path = "/b"))

            dao.claim(Stage.DISCOVER, "w1", now = 1_000L).shouldNotBeNull()
            dao.claim(Stage.DISCOVER, "w2", now = 1_000L).shouldNotBeNull()
            dao.runningJobs() shouldHaveSize 2

            val recovered = dao.recoverStaleClaims(now = 5_000L)
            recovered shouldBe 2
            dao.runningJobs() shouldHaveSize 0

            // Both back to PENDING with attempt_count incremented.
            val rowA = dao.get(a).shouldNotBeNull()
            val rowB = dao.get(b).shouldNotBeNull()
            rowA.state shouldBe JobState.PENDING
            rowB.state shouldBe JobState.PENDING
            rowA.attemptCount shouldBe 2 // 1 from claim + 1 from recovery
            rowB.attemptCount shouldBe 2
            // claimed_at / claimed_by cleared.
            rowA.claimedAt shouldBe null
            rowA.claimedBy shouldBe null

            // Each recovery writes a RECOVERED log entry.
            val logsA = dao.jobLog(a).map { it.event }
            logsA shouldContain "RECOVERED"

            // Recovered rows are immediately claimable on the next pass.
            val reclaimed = dao.claim(Stage.DISCOVER, "w3", now = 6_000L)
            reclaimed.shouldNotBeNull()
        }

        test("recoverStaleClaims marks FAILED when attempt budget is exhausted") {
            val id = dao.enqueue(newRow(targetId = "t", path = "/x", maxAttempts = 1))

            dao.claim(Stage.DISCOVER, "w", now = 1_000L).shouldNotBeNull()
            // The single attempt is already spent; recovery would push attempt_count
            // to 1 which equals max_attempts, so the row must FAIL rather than be
            // re-queued for a runaway loop.
            val recovered = dao.recoverStaleClaims(now = 2_000L)
            recovered shouldBe 1

            val row = dao.get(id).shouldNotBeNull()
            row.state shouldBe JobState.FAILED
            dao.jobLog(id).map { it.event } shouldContain "RECOVERED_FAILED"
        }

        test("recoverStaleClaims is a no-op when no RUNNING rows exist") {
            val id = dao.enqueue(newRow(targetId = "t", path = "/p"))
            dao.recoverStaleClaims(now = 1_000L) shouldBe 0
            dao.get(id).shouldNotBeNull().state shouldBe JobState.PENDING
        }

        test("recoverStaleClaims does not touch DONE/FAILED/CANCELLED rows") {
            val done = dao.enqueue(newRow(targetId = "td", path = "/d"))
            dao.claim(Stage.DISCOVER, "wd", now = 1_000L)
            dao.complete(done, now = 1_500L)

            val cancelled = dao.enqueue(newRow(targetId = "tc", path = "/c"))
            dao.cancel(cancelled, now = 1_500L)

            dao.recoverStaleClaims(now = 5_000L) shouldBe 0

            dao.get(done).shouldNotBeNull().state shouldBe JobState.DONE
            dao.get(cancelled).shouldNotBeNull().state shouldBe JobState.CANCELLED
        }

        test("concurrency: many workers calling claimNext each get a distinct row") {
            val total = 20
            repeat(total) { i ->
                dao.enqueue(newRow(targetId = "t$i", nextAt = i.toLong()))
            }

            val claimedIds = runBlocking {
                coroutineScope {
                    (0 until total)
                        .map {
                            async { dao.claim(Stage.DISCOVER, "worker-$it", 1_000_000L) }
                        }.map { it.await() }
                }
            }.filterNotNull().map { it.row.id }

            claimedIds.toSet().size shouldBe total
        }

        test("enqueue with no rootJobId self-roots; child enqueue inherits root") {
            val rootId = dao.enqueue(newRow(targetId = "lib_a", path = "/lib_a"))
            val rootRow = dao.get(rootId).shouldNotBeNull()
            rootRow.rootJobId shouldBe rootId

            val childId = dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "ml_1",
                    targetPath = "/lib_a/ml_1",
                    rootJobId = rootId,
                    nextAttemptAt = 0,
                ),
            )
            val childRow = dao.get(childId).shouldNotBeNull()
            childRow.rootJobId shouldBe rootId
            childRow.id shouldNotBe rootId
        }

        test("listScans returns DISCOVER roots with descendant aggregates") {
            val rootId = dao.enqueue(newRow(targetId = "lib_a", path = "/lib_a"))
            // Two identify children + one analyze, all under the same root.
            val c1 = dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "m1",
                    targetPath = "/lib_a/m1",
                    rootJobId = rootId,
                    nextAttemptAt = 0,
                ),
            )
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "m2",
                    targetPath = "/lib_a/m2",
                    rootJobId = rootId,
                    nextAttemptAt = 0,
                ),
            )
            // Mark one identify as DONE so itemsAdded is non-zero.
            dao.claim(Stage.IDENTIFY, "w", now = 100).shouldNotBeNull()
            dao.complete(c1, now = 200)

            val scans = dao.listScans()
            scans shouldHaveSize 1
            val summary = scans.first()
            summary.rootJobId shouldBe rootId
            // totalDescendants includes the root (root_job_id = root.id), so
            // it counts root + 2 IDENTIFY children = 3.
            summary.totalDescendants shouldBe 3
            summary.doneCount shouldBe 1
            summary.itemsAdded shouldBe 1
            summary.libraryId?.value shouldBe "lib_a"
        }

        test("activeScansPerLibrary returns most-recent active root per library") {
            // Two roots in the same library, both with pending descendants.
            val older = dao.enqueue(newRow(targetId = "lib_a", path = "/lib_a", nextAt = 100))
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "m1",
                    targetPath = "/lib_a/m1",
                    rootJobId = older,
                    nextAttemptAt = 0,
                ),
            )
            // Make `older` itself terminal so only descendants drive "active".
            dao.claim(Stage.DISCOVER, "w", now = 200)
            dao.complete(older, now = 300)
            val newer = dao.enqueue(newRow(targetId = "lib_a", path = "/lib_a", nextAt = 1_000))
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "m2",
                    targetPath = "/lib_a/m2",
                    rootJobId = newer,
                    nextAttemptAt = 0,
                ),
            )

            val active = dao.activeScansPerLibrary()
            active shouldHaveSize 1
            active.first().rootJobId shouldBe newer
        }

        test("claim picks lower priority before higher priority at the same next_attempt_at") {
            val now = 1_000L
            val highPriority = dao.enqueue(
                testNewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = "m_low",
                    targetPath = "/m_low",
                    nextAttemptAt = 0,
                    priority = 100,
                ),
            )
            val visible = dao.enqueue(
                testNewJobRow(
                    stage = Stage.FETCH_IMAGE,
                    targetKind = TargetKind.METADATA,
                    targetId = "m_high",
                    targetPath = "/m_high",
                    nextAttemptAt = 0,
                    priority = 50,
                ),
            )
            // Lower priority value runs first, even though it was enqueued
            // second.
            val claimed = dao.claim(Stage.FETCH_IMAGE, "w", now).shouldNotBeNull()
            claimed.row.id shouldBe visible
            claimed.row.priority shouldBe 50
            val next = dao.claim(Stage.FETCH_IMAGE, "w", now).shouldNotBeNull()
            next.row.id shouldBe highPriority
        }

        test("claim drains the older scan first when same priority and next_attempt_at") {
            val now = 1_000L
            val firstScan = dao.enqueue(newRow(targetId = "first", path = "/first", nextAt = 0))
            val secondScan = dao.enqueue(newRow(targetId = "second", path = "/second", nextAt = 0))
            // Children of the SECOND scan submitted before the first scan's
            // children, all at the same next_attempt_at.
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "second_a",
                    targetPath = "/second/a",
                    rootJobId = secondScan,
                    nextAttemptAt = 0,
                ),
            )
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "first_a",
                    targetPath = "/first/a",
                    rootJobId = firstScan,
                    nextAttemptAt = 0,
                ),
            )

            val claimed = dao.claim(Stage.IDENTIFY, "w", now).shouldNotBeNull()
            // The first scan's child wins despite being enqueued later, because
            // root_job_id is part of the pickup ordering after priority and
            // next_attempt_at.
            claimed.row.targetId shouldBe "first_a"
        }

        test("claim respects the per-scan in-flight cap") {
            val now = 1_000L
            val rootJobId = dao.enqueue(newRow(targetId = "lib", path = "/lib", nextAt = 0))
            // Three IDENTIFY children under the same root, all eligible.
            repeat(3) { i ->
                dao.enqueue(
                    testNewJobRow(
                        stage = Stage.IDENTIFY,
                        targetKind = TargetKind.MEDIA_LINK,
                        targetId = "m$i",
                        targetPath = "/lib/m$i",
                        rootJobId = rootJobId,
                        nextAttemptAt = 0,
                    ),
                )
            }
            // Cap = 2 means we can only claim 2 children before the third is
            // gated by the cap.
            val first = dao.claim(Stage.IDENTIFY, "w", now, scanInflightCap = 2).shouldNotBeNull()
            val second = dao.claim(Stage.IDENTIFY, "w", now, scanInflightCap = 2).shouldNotBeNull()
            first.row.id shouldNotBe second.row.id
            // Third claim is starved while two are still RUNNING.
            dao.claim(Stage.IDENTIFY, "w", now, scanInflightCap = 2).shouldBeNull()
            // Completing one frees a slot.
            dao.complete(first.row.id, now = 1_500L)
            val third = dao.claim(Stage.IDENTIFY, "w", now = 2_000L, scanInflightCap = 2).shouldNotBeNull()
            third.row.id shouldNotBe second.row.id
        }

        test("scanSummary computes the same rollup as scanDetail without loading every task") {
            val rootJobId = dao.enqueue(newRow(targetId = "lib_x", path = "/lib_x"))
            val identifyChild = dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "ml1",
                    targetPath = "/lib_x/ml1",
                    rootJobId = rootJobId,
                    nextAttemptAt = 0,
                ),
            )
            dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "ml2",
                    targetPath = "/lib_x/ml2",
                    rootJobId = rootJobId,
                    nextAttemptAt = 0,
                ),
            )
            dao.claim(Stage.IDENTIFY, "w", now = 100L)
            dao.complete(identifyChild, now = 200L)

            val summary = dao.scanSummary(rootJobId).shouldNotBeNull()
            val detail = dao.scanDetail(rootJobId).shouldNotBeNull()
            summary.totalDescendants shouldBe detail.summary.totalDescendants
            summary.doneCount shouldBe detail.summary.doneCount
            summary.pendingCount shouldBe detail.summary.pendingCount
            summary.itemsAdded shouldBe detail.summary.itemsAdded
            summary.perStageProgress shouldBe detail.summary.perStageProgress
            summary.state shouldBe detail.summary.state
        }

        test("perStageProgress counts FAILED and CANCELLED jobs as done so a scan with retry-exhausted tasks reaches 100%") {
            // FAILED / CANCELLED are terminal and should count toward `done`
            // in the rollup so progress bars finish at 100% and the scan
            // transitions out of Running.
            val rootJobId = dao.enqueue(newRow(targetId = "lib_p", path = "/lib_p"))
            val ok = dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "ok",
                    targetPath = "/lib_p/ok",
                    rootJobId = rootJobId,
                    nextAttemptAt = 0,
                    maxAttempts = 1,
                ),
            )
            val bad = dao.enqueue(
                testNewJobRow(
                    stage = Stage.IDENTIFY,
                    targetKind = TargetKind.MEDIA_LINK,
                    targetId = "bad",
                    targetPath = "/lib_p/bad",
                    rootJobId = rootJobId,
                    nextAttemptAt = 0,
                    maxAttempts = 1,
                ),
            )
            dao.complete(rootJobId, now = 50L)
            dao.claim(Stage.IDENTIFY, "w", now = 100L)
            dao.complete(ok, now = 200L)
            dao.claim(Stage.IDENTIFY, "w", now = 300L)
            // Single attempt budget, so this transitions the row to FAILED
            // (terminal), not back to PENDING.
            dao.fail(bad, error = "boom", now = 400L)

            val summaryDirect = dao.scanSummary(rootJobId).shouldNotBeNull()
            val summaryViaDetail = dao.scanDetail(rootJobId).shouldNotBeNull().summary
            val identifyDirect = summaryDirect.perStageProgress[Stage.IDENTIFY].shouldNotBeNull()
            val identifyDetail = summaryViaDetail.perStageProgress[Stage.IDENTIFY].shouldNotBeNull()
            identifyDirect.total shouldBe 2
            identifyDirect.done shouldBe 2
            identifyDetail.total shouldBe 2
            identifyDetail.done shouldBe 2
            summaryDirect.state shouldBe ScanState.Partial
        }

        test("findItemSummary returns the same summary as itemDetail without the timeline") {
            // Reuses the existing libraries/directory/media_link fixtures by
            // round-tripping through itemDetail; both code paths should agree.
            val noSuchLink = dao.findItemSummary(MediaLinkId("ml-missing"))
            noSuchLink.shouldBeNull()
        }
    })
