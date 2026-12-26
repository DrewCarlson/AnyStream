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
package anystream.service.tasks

import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ServerTasksTest :
    FunSpec({
        val start = Instant.fromEpochMilliseconds(0)

        test("a backup is due after the interval since the last one, also when the server started again") {
            fun wait(
                interval: Duration = 24.hours,
                last: Duration? = null,
                attempt: Duration? = null,
                serverStart: Duration = ZERO,
            ) = findBackupWait(interval, last, attempt, serverStart)
            wait() shouldBe 10.minutes
            wait(serverStart = 4.minutes) shouldBe 6.minutes
            wait(serverStart = 1.hours) shouldBe ZERO
            wait(last = 23.hours) shouldBe 1.hours
            wait(last = 30.hours) shouldBe 10.minutes
            wait(last = 1.hours, attempt = 1.hours, serverStart = 6.hours) shouldBe 23.hours
            // A failed one.
            wait(last = 24.hours, attempt = 20.minutes, serverStart = 6.hours) shouldBe 40.minutes
            wait(interval = ZERO, last = 30.hours).shouldBeNull()
        }

        test("a task runs regularly, at once when it is requested, and goes on after it failed") {
            runTest {
                val runs = mutableListOf<Pair<Long, Boolean>>()
                var next: Duration? = 1.hours
                var problem: String? = null
                val task = createTask({ last -> next?.let { it - (last ?: currentTime.milliseconds) } }) { isRequested ->
                    runs += currentTime / 60_000 to isRequested
                    problem?.let(::error)
                }
                val loop = launch { task.run() }
                advanceTimeBy(121.minutes)
                runs shouldBe listOf(60L to false, 120L to false)
                task.toView().nextStartAt shouldBe start + 3.hours

                problem = "Broken"
                task.request()
                task.toView().isRunning shouldBe true
                runCurrent()
                runs.last() shouldBe (121L to true)
                task.toView().run {
                    isRunning shouldBe false
                    this.problem shouldBe "Broken"
                    lastStartedAt shouldBe start + 121.minutes
                }

                problem = null
                advanceTimeBy(61.minutes)
                runs.last() shouldBe (181L to false)
                task.toView().problem.shouldBeNull()

                next = null
                advanceTimeBy(10.hours)
                runs.size shouldBe 4
                // Turned on again.
                next = 1.hours
                advanceTimeBy(1.minutes)
                runCurrent()
                runs.size shouldBe 5
                loop.cancel()
            }
        }

        test("a running task isn't started again, and ends with the server") {
            runTest {
                var count = 0
                val ended = CompletableDeferred<Unit>()
                val task = createTask({ null }) {
                    count++
                    ended.await()
                }
                val loop = launch { task.run() }
                task.request()
                runCurrent()
                task.toView().run {
                    isRunning shouldBe true
                    lastStartedAt.shouldNotBeNull()
                    nextStartAt.shouldBeNull()
                }
                repeat(3) { task.request() }
                ended.complete(Unit)
                runCurrent()
                count shouldBe 1
                loop.cancel()
                runCurrent()
                loop.isCompleted shouldBe true
            }
        }

        test("a task goes on when the clock is set back, before and after it ran") {
            runTest {
                var correction = ZERO
                var count = 0
                val clock = object : Clock {
                    override fun now() = start + currentTime.milliseconds + correction
                }
                val serverStart = testTimeSource.markNow()
                val task =
                    createTask({ last -> last?.let { 5.minutes - it } ?: (10.minutes - serverStart.elapsedNow()) }, clock) { count++ }
                val loop = launch { task.run() }
                advanceTimeBy(5.minutes)
                correction = -30.days
                advanceTimeBy(5.minutes)
                runCurrent()
                count shouldBe 1
                task.toView().run {
                    lastStartedAt shouldBe clock.now()
                    nextStartAt shouldBe clock.now() + 5.minutes
                }

                correction = -60.days
                advanceTimeBy(25.minutes)
                runCurrent()
                count shouldBe 6
                loop.cancel()
            }
        }

        test("others hear about the start and the end of a task, with what it did") {
            runTest {
                val task = ScheduledTask(
                    id = "test",
                    name = "Test",
                    description = "",
                    clock = object : Clock {
                        override fun now() = Instant.fromEpochMilliseconds(currentTime)
                    },
                    timeSource = testTimeSource,
                    findWait = { null },
                ) {
                    delay(1.minutes)
                    removed = 3
                }
                val loop = launch { task.run() }
                runCurrent()
                val before = scheduledTaskChanges.value
                task.runningSince.shouldBeNull()
                task.request()
                runCurrent()
                task.runningSince shouldBe start
                (scheduledTaskChanges.value > before) shouldBe true
                advanceTimeBy(2.minutes)
                task.runningSince.shouldBeNull()
                task.lastRun.shouldNotBeNull().run {
                    report.removed shouldBe 3
                    isRequested shouldBe true
                    finishedAt shouldBe start + 1.minutes
                }

                task.request()
                runCurrent()
                loop.cancel()
                runCurrent()
                task.runningSince.shouldBeNull()
            }
        }

        test("a task that only starts work of the libraries runs until that is done") {
            fun createActivity(
                kind: ActivityKind,
                state: ActivityState,
            ) = ActivityTask(id = kind.name, kind = kind, state = state, startedAt = start)

            val scan = createActivity(ActivityKind.SCAN, ActivityState.RUNNING)
            hasStartedWork("libraries", listOf(scan)) shouldBe true
            hasStartedWork("libraries", emptyList()) shouldBe false
            hasStartedWork("metadata", listOf(scan)) shouldBe false
            hasStartedWork("metadata", listOf(createActivity(ActivityKind.METADATA, ActivityState.RUNNING))) shouldBe true
            hasStartedWork("metadata", listOf(createActivity(ActivityKind.METADATA, ActivityState.WAITING))) shouldBe false
            hasStartedWork("backup", listOf(scan)) shouldBe false
            runTest {
                val task = createTask({ 1.hours }) {}
                task.toView().isRunning shouldBe false
                task.toView(hasStartedWork = true).run { isRunning to nextStartAt } shouldBe (true to null)
            }
        }

        test("a task whose settings can't be read is tried again later") {
            runTest {
                var isBroken = true
                var count = 0
                val task = createTask({ last -> if (isBroken) error("Broken") else last?.let { 1.hours - it } ?: ZERO }) { count++ }
                val loop = launch { task.run() }
                advanceTimeBy(5.minutes)
                count shouldBe 0
                isBroken = false
                advanceTimeBy(2.minutes)
                count shouldBe 1
                loop.cancel()
            }
        }
    })

private fun TestScope.createTask(
    findWait: suspend (Duration?) -> Duration?,
    clock: Clock = object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(currentTime)
    },
    work: suspend (Boolean) -> Unit,
) = ScheduledTask(
    id = "test",
    name = "Test",
    description = "",
    clock = clock,
    timeSource = testTimeSource,
    findWait = findWait,
    work = { work(it) },
)
