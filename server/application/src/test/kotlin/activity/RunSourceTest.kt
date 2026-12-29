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
import anystream.db.ActivityHistoryDao
import anystream.library.jobs.ActivityTouched
import anystream.library.jobs.JobDao
import anystream.library.jobs.OperationKind
import anystream.library.jobs.OperationSummaryRow
import anystream.library.jobs.ScanState
import anystream.library.observability.ActivityQueries
import anystream.models.RunCause
import anystream.models.api.ActivityHistoryEntry
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class RunSourceTest :
    FunSpec({
        test("the result of a run that ends while the active ones are read isn't lost") {
            runTest {
                val fixture = Fixture(this)
                fixture.active = listOf(createRun(1, files = 5))
                advanceTimeBy(5.seconds)
                fixture.onRead = {
                    fixture.onRead = {}
                    fixture.settle(createRun(1, files = 5, processed = 5, added = 2, state = ScanState.Completed))
                    delay(1.milliseconds)
                }
                advanceTimeBy(60.seconds)
                fixture.entries.single().run { done to added } shouldBe (5 to 2)
            }
        }

        test("an automatic scan is recorded when it found new files, also without a match") {
            runTest {
                val fixture = Fixture(this)
                fixture.hasNewFiles = true
                fixture.settle(createRun(1, files = 3, processed = 3, state = ScanState.Partial))
                advanceTimeBy(20.seconds)
                fixture.entries.single().run { done to added } shouldBe (3 to 0)

                fixture.entries.clear()
                fixture.hasNewFiles = false
                fixture.settle(createRun(2, files = 3, processed = 3, state = ScanState.Partial))
                advanceTimeBy(20.seconds)
                fixture.entries.shouldBeEmpty()
            }
        }

        test("a refresh that starts after another one was cancelled can be cancelled too") {
            runTest {
                val fixture = Fixture(this)

                fun createRefresh(
                    id: Long,
                    cause: RunCause = RunCause.USER,
                ) = createRun(id, OperationKind.REFRESH_METADATA, cause = cause)

                val scheduled = createRefresh(1, RunCause.SCHEDULE)
                fixture.active = listOf(scheduled, createRefresh(2))
                advanceTimeBy(40.seconds)
                fixture.source.cancel(METADATA_TASK) shouldBe CancelResult.PART
                fixture.canCancel shouldBe false
                advanceTimeBy(40.seconds)
                fixture.canCancel shouldBe false

                fixture.active = listOf(scheduled, createRefresh(2), createRefresh(3))
                advanceTimeBy(40.seconds)
                fixture.canCancel shouldBe true
                fixture.active = listOf(createRefresh(3))
                advanceTimeBy(40.seconds)
                fixture.source.cancel(METADATA_TASK) shouldBe CancelResult.ALL
                fixture.source.cancel(METADATA_TASK) shouldBe null
                coVerify(exactly = 1) { fixture.activityQueries.cancelOperation(JobId(2)) }
                coVerify(exactly = 1) { fixture.activityQueries.cancelOperation(JobId(3)) }
            }
        }
    })

private class Fixture(
    scope: TestScope,
) {
    var active = emptyList<OperationSummaryRow>()

    /** Called after the active runs were read, but before anybody knows them. */
    var onRead: suspend () -> Unit = {}
    var hasNewFiles = false
    val entries = mutableListOf<ActivityHistoryEntry>()
    private val changes = MutableSharedFlow<ActivityTouched>(extraBufferCapacity = 10)
    private val jobDao = mockk<JobDao> {
        every { activityChanges } returns changes
        // They are deleted right after they have ended.
        coEvery { operationSummary(any()) } returns null
        coEvery { runningJobs() } returns emptyList()
        coEvery { targetLabels(any()) } returns emptyMap()
    }
    val activityQueries = mockk<ActivityQueries> {
        coEvery { activeOperations() } coAnswers { active.also { onRead() } }
        coEvery { cancelOperation(any()) } returns 1
    }
    private val runQueries = mockk<RunQueries> {
        coEvery { findWaits(any()) } returns emptyMap()
        coEvery { findLaterAttempt(any()) } returns null
        coEvery { countDueTitles(any()) } returns 0
        coEvery { hasNewFiles(any(), any()) } answers { this@Fixture.hasNewFiles }
    }
    private val historyDao = mockk<ActivityHistoryDao> { coEvery { add(capture(entries), any(), any()) } returns 1 }
    val source =
        RunSource(jobDao, activityQueries, runQueries, mockk(), ActivityHistory(historyDao), mockk(), scope.backgroundScope).apply {
            clock = object : Clock {
                override fun now() = RUN_START + scope.currentTime.milliseconds
            }
        }

    val canCancel: Boolean get() = source.tasks.value
        .single()
        .canCancel

    fun settle(run: OperationSummaryRow) {
        active = active.filter { it.rootJobId != run.rootJobId }
        changes.tryEmit(ActivityTouched(setOf(run.rootJobId), emptySet(), listOf(run)))
    }
}
