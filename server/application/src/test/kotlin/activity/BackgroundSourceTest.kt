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

import anystream.db.BackgroundFailure
import anystream.db.BackgroundFailureDao
import anystream.db.WorkTarget
import anystream.db.WorkTargetDao
import anystream.db.WorkTargetInfo
import anystream.jobs.BackgroundState
import anystream.jobs.BackgroundWork
import anystream.jobs.DownloadConversions
import anystream.jobs.FinishedFile
import anystream.jobs.LoudnessScheduler
import anystream.jobs.MarkerScheduler
import anystream.jobs.PreparedVersionScheduler
import anystream.jobs.PreviewScheduler
import anystream.models.MediaLinkId
import anystream.models.api.ActivityItemState
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityWaitingReason
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class BackgroundSourceTest :
    FunSpec({
        val time = Instant.fromEpochSeconds(1_000)
        val previewState = MutableStateFlow(BackgroundState())
        val versionState = MutableStateFlow(BackgroundState())
        val downloadState = MutableStateFlow(BackgroundState())
        val isProcessorBusy = MutableStateFlow(false)
        val pauseState = MutableStateFlow(PauseState())
        val previews = mockk<PreviewScheduler>(relaxUnitFun = true) { every { state } returns previewState }
        val preparedVersions = mockk<PreparedVersionScheduler>(relaxUnitFun = true) { every { state } returns versionState }
        val downloads = mockk<DownloadConversions>(relaxUnitFun = true) { every { state } returns downloadState }
        val source = BackgroundSource(
            previews = previews,
            markers = mockk<MarkerScheduler> { every { state } returns MutableStateFlow(BackgroundState()) },
            loudness = mockk<LoudnessScheduler> { every { state } returns MutableStateFlow(BackgroundState()) },
            preparedVersions = preparedVersions,
            downloads = downloads,
            work = mockk<BackgroundWork> { every { isWaitingForProcessor } returns isProcessorBusy },
            pause = mockk<BackgroundPause> { every { state } returns pauseState },
            targets = mockk<WorkTargetDao> {
                coEvery { describe(any()) } answers {
                    firstArg<Collection<WorkTarget>>().associateWith { WorkTargetInfo("Title of ${(it as WorkTarget.File).id}") }
                }
            },
            failures = mockk<BackgroundFailureDao> {
                val failure = BackgroundFailure(MediaLinkId("b"), "/b.mkv", "Movies", "Damaged", time)
                coEvery { find(ActivityKind.PREVIEWS) } returns listOf(failure)
            },
        )

        beforeTest {
            listOf(previewState, versionState, downloadState).forEach { it.value = BackgroundState() }
            isProcessorBusy.value = false
            pauseState.value = PauseState()
        }

        test("a task waits only when none of its files is processed") {
            source.tasks.first().shouldBeEmpty()
            isProcessorBusy.value = true
            previewState.value = BackgroundState(done = 1, total = 10, current = List(5) { "$it.mkv" }, startedAt = time)
            source.tasks.first().single().run {
                id shouldBe "previews"
                state shouldBe ActivityState.RUNNING
                left shouldBe 9
                current.size shouldBe 4
            }
            previewState.value = BackgroundState(done = 6, total = 10, startedAt = time)
            source.tasks.first().single().run {
                state shouldBe ActivityState.WAITING
                waiting shouldBe ActivityWaitingReason.TRANSCODING
            }
            pauseState.value = PauseState(isPaused = true, until = time)
            previewState.value = BackgroundState(done = 6, total = 10, waiting = ActivityWaitingReason.PAUSED, startedAt = time)
            source.tasks.first().single().run {
                waiting shouldBe ActivityWaitingReason.PAUSED
                waitingUntil shouldBe time
            }
        }

        test("the files of a task are those that it works on and those that it has finished") {
            source.findItems("previews") shouldBe null
            previewState.value = BackgroundState(
                done = 2,
                total = 10,
                current = listOf("c.mkv"),
                currentFiles = listOf(MediaLinkId("c")),
                startedAt = time,
                finished = listOf(
                    FinishedFile(MediaLinkId("before"), true, time - 1.minutes),
                    FinishedFile(MediaLinkId("a"), true, time + 1.minutes),
                    FinishedFile(MediaLinkId("b"), false, time + 2.minutes),
                ),
            )
            val items = source.findItems("previews").orEmpty()
            items.map { it.title to it.state } shouldBe listOf(
                "Title of c" to ActivityItemState.RUNNING,
                "Title of b" to ActivityItemState.FAILED,
                "Title of a" to ActivityItemState.DONE,
            )
            items.map { it.message } shouldBe listOf(null, "Damaged", null)
        }

        test("only work that lacks space can be tried right away") {
            source.retry("previews") shouldBe false
            previewState.value = BackgroundState(total = 10, waiting = ActivityWaitingReason.DISK_FULL, startedAt = time)
            source.retry("previews") shouldBe true
            verify(exactly = 1) { previews.wakeUp() }
            source.retry("optimize") shouldBe false
            versionState.value = BackgroundState(total = 1, waiting = ActivityWaitingReason.DISK_FULL, startedAt = time)
            source.retry("optimize") shouldBe true
            verify(exactly = 1) {
                preparedVersions.wakeUp()
                downloads.wakeUp()
            }
        }

        test("optimized versions and conversions for downloads are one task") {
            versionState.value = BackgroundState(
                done = 1,
                total = 3,
                waiting = ActivityWaitingReason.PAUSED,
                startedAt = time,
                succeeded = 4,
            )
            downloadState.value = BackgroundState(total = 2, current = listOf("a.mkv"), startedAt = time, failed = 1)
            source.tasks.first().single().run {
                id shouldBe "optimize"
                state shouldBe ActivityState.RUNNING
                done to total shouldBe (1 to 5)
                current shouldBe listOf("a.mkv")
            }
            source.totals.first().last() shouldBe WorkTotals(ActivityKind.OPTIMIZE, done = 4, failed = 1)
            downloadState.value = BackgroundState(failed = 1)
            source.tasks
                .first()
                .single()
                .waiting shouldBe ActivityWaitingReason.PAUSED
        }
    })
