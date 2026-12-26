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
package anystream.activity

import anystream.commands.JobId
import anystream.library.jobs.OperationKind
import anystream.library.jobs.ScanState
import anystream.library.jobs.StageProgress
import anystream.models.RunCause
import anystream.models.Stage
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityResult
import anystream.models.api.ActivityState
import anystream.models.api.ActivityWaitingReason
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class RunBatchesTest :
    FunSpec({
        val start = RUN_START

        fun createRefresh(
            id: Long,
            cause: RunCause = RunCause.SCHEDULE,
            state: ScanState = ScanState.Running,
        ) = createRun(id, OperationKind.REFRESH_METADATA, cause = cause, state = state, done = if (state == ScanState.Completed) 1 else 0)

        test("the scans of all folders of a library are one task") {
            val batches = RunBatches()
            val runs = listOf(
                createRun(1, files = 10, processed = 4, cause = RunCause.USER),
                createRun(2, files = 6, processed = 1),
            )
            val task = batches.update(RunState(runs, current = mapOf(JobId(1) to listOf("Memento.mkv"))), start).single()
            task.id shouldBe "scan:movies"
            task.libraryName shouldBe "Movies"
            task.done to task.total shouldBe (5 to 16)
            task.current shouldBe listOf("Memento.mkv")
            task.isRequested shouldBe true
            batches.findCancellable(task.id) shouldBe listOf(JobId(1), JobId(2))
        }

        test("a scan that starts before a cancelled one has stopped can be cancelled") {
            val batches = RunBatches()
            batches.update(RunState(listOf(createRun(1))), start)
            batches.markCancelled(batches.findCancellable("scan:movies"))
            batches.hasOtherWork("scan:movies") shouldBe false
            batches.update(RunState(listOf(createRun(1))), start + 1.seconds).single().canCancel shouldBe false
            batches.update(RunState(listOf(createRun(1), createRun(2))), start + 2.seconds).single().canCancel shouldBe true
            batches.findCancellable("scan:movies") shouldBe listOf(JobId(2))
            batches.hasOtherWork("scan:movies") shouldBe true
        }

        test("the total is unknown until all files are found") {
            val task = RunBatches().update(RunState(listOf(createRun(1, files = 30, processed = 2, isDiscovered = false))), start).single()
            task.done to task.total shouldBe (30 to null)
        }

        test("a finished batch has the results of all its runs") {
            val batches = RunBatches()
            batches.update(RunState(listOf(createRun(1), createRun(2))), start)
            val ended = listOf(1L, 2L).map { createRun(it, files = 5, processed = 5, added = 2, state = ScanState.Completed) }
            batches.update(RunState(ended = ended), start + 1.seconds).shouldBeEmpty()
            batches.takeFinished().shouldBeEmpty()
            batches.update(RunState(), start + 1.seconds + BATCH_ENDS_AFTER)
            val finished = batches.takeFinished().single()
            finished.hasChanges shouldBe true
            finished.entry.run {
                kind shouldBe ActivityKind.SCAN
                libraryName shouldBe "Movies"
                result shouldBe ActivityResult.DONE
                done shouldBe 10
                added shouldBe 4
            }
            batches.checkAgainIn.shouldBeNull()
        }

        test("a run that ended before anybody saw it is counted once") {
            val batches = RunBatches()
            val run = createRun(1, files = 1, processed = 1, added = 1, state = ScanState.Completed)
            batches.update(RunState(ended = listOf(run)), start)
            batches.update(RunState(ended = listOf(run)), start + 1.seconds)
            batches.update(RunState(), start + 1.minutes)
            batches
                .takeFinished()
                .single()
                .entry.added shouldBe 1
        }

        test("scheduled refreshes of single titles are one steady task") {
            val batches = RunBatches()
            batches.update(RunState(listOf(createRefresh(1))), start)
            batches.isRefreshingBySchedule shouldBe true
            val ended = RunState(ended = listOf(createRefresh(1, state = ScanState.Completed)), dueTitles = 9)
            batches.update(ended, start + 1.seconds).single().run {
                id shouldBe METADATA_TASK
                state shouldBe ActivityState.RUNNING
                done to total shouldBe (1 to 10)
                canCancel shouldBe false
            }
            batches.update(RunState(dueTitles = 9), start + 1.minutes).single().done shouldBe 1
            batches.update(RunState(dueTitles = 0), start + 2.minutes).shouldBeEmpty()
            batches
                .takeFinished()
                .single()
                .entry.done shouldBe 1
        }

        test("runs that only wait for the provider are one waiting task instead of scans") {
            val batches = RunBatches()
            val until = start + 4.minutes
            val runs = listOf(createRun(1, files = 3), createRefresh(2, cause = RunCause.USER))
            val task = batches.update(RunState(runs, waits = mapOf(JobId(1) to until + 1.minutes, JobId(2) to until)), start).single()
            task.id shouldBe METADATA_TASK
            task.state shouldBe ActivityState.WAITING
            task.waiting shouldBe ActivityWaitingReason.PROVIDER
            task.waitingUntil shouldBe until
            task.canRetry shouldBe true
            batches.findWaiting() shouldBe setOf(JobId(1), JobId(2))
            batches.findCancellable(METADATA_TASK).toSet() shouldBe setOf(JobId(1), JobId(2))
        }

        test("a short wait is still work") {
            val state = RunState(listOf(createRun(1, files = 3)), waits = mapOf(JobId(1) to start + 5.seconds))
            RunBatches().update(state, start).single().kind shouldBe ActivityKind.SCAN
        }

        test("files that are tried again later are a waiting task that can't be cancelled") {
            val later = LaterAttempt(at = start + 30.minutes, since = start - 30.minutes)
            RunBatches().update(RunState(later = later), start).single().run {
                state shouldBe ActivityState.WAITING
                waitingUntil shouldBe later.at
                startedAt shouldBe later.since
                canCancel shouldBe false
            }
        }

        test("a scan that only loads pictures is metadata with their progress") {
            val pictures = StageProgress(total = 40, done = 10, running = 1)
            val run = createRun(1, files = 3, processed = 3, state = ScanState.Completed)
                .copy(backgroundTasks = 30, perStageProgress = mapOf(Stage.FETCH_IMAGE to pictures))
            RunBatches().update(RunState(listOf(run)), start).single().run {
                kind shouldBe ActivityKind.METADATA
                total.shouldBeNull()
                progress shouldBe 0.25f
            }
        }
    })
