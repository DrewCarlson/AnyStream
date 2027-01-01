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

import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import anystream.models.api.ActivityWaitingReason
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class SteadyTasksTest :
    FunSpec({
        val start = Instant.fromEpochSeconds(1_800_000_000)

        fun createTask(
            done: Int = 0,
            total: Int? = 10,
            waiting: ActivityWaitingReason? = null,
            waitingUntil: Instant? = null,
            kind: ActivityKind = ActivityKind.PREVIEWS,
            canCancel: Boolean = true,
        ) = ActivityTask(
            id = kind.name.lowercase(),
            kind = kind,
            state = if (waiting == null) ActivityState.RUNNING else ActivityState.WAITING,
            done = done,
            total = total,
            waiting = waiting,
            waitingUntil = waitingUntil,
            canCancel = canCancel,
            startedAt = start,
        )

        fun SteadyTasks.at(
            seconds: Int,
            vararg tasks: ActivityTask,
        ) = update(tasks.toList(), seconds.seconds, start + seconds.seconds)

        test("work appears after 2 seconds, and short work never does") {
            val steady = SteadyTasks()
            steady.at(0, createTask()).shouldBeEmpty()
            steady.changesAt shouldBe 2.seconds
            steady.at(1).shouldBeEmpty()
            steady.at(3).shouldBeEmpty()
            steady.changesAt.shouldBeNull()

            steady.at(10, createTask()).shouldBeEmpty()
            steady.at(12, createTask()).single().state shouldBe ActivityState.RUNNING
        }

        test("finished work is shown as done for 5 seconds") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask(done = 9))
            steady.at(3).single().state shouldBe ActivityState.RUNNING
            steady.changesAt shouldBe 5.seconds
            steady.at(5).single().run {
                state shouldBe ActivityState.DONE
                done shouldBe 10
                canCancel shouldBe false
            }
            steady.changesAt shouldBe 10.seconds
            steady.at(10).shouldBeEmpty()
        }

        test("nothing changes when the next file follows soon") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            steady.at(3).single().state shouldBe ActivityState.RUNNING
            steady.at(4, createTask()).single().state shouldBe ActivityState.RUNNING
        }

        test("the bar waits when more work is found") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask(done = 5)).single().progress shouldBe 0.5f
            steady.at(3, createTask(done = 6, total = 20)).single().run {
                progress shouldBe 0.5f
                left shouldBe 14
            }
            steady.at(4, createTask(done = 15, total = 20)).single().run {
                progress shouldBe 0.75f
                shownProgress.shouldBeNull()
            }
        }

        test("only long waits are shown") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            val waiting = createTask(waiting = ActivityWaitingReason.TRANSCODING)
            steady.at(3, waiting).single().state shouldBe ActivityState.RUNNING
            steady.changesAt shouldBe 13.seconds
            steady.at(13, waiting).single().run {
                state shouldBe ActivityState.WAITING
                this.waiting shouldBe ActivityWaitingReason.TRANSCODING
            }
            steady.at(14, createTask()).single().state shouldBe ActivityState.RUNNING
        }

        test("a pause and a wait for a known time are shown right away") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            steady.at(3, createTask(waiting = ActivityWaitingReason.PAUSED)).single().state shouldBe ActivityState.WAITING
            steady.at(4, createTask())
            val until = start + 10.minutes
            steady
                .at(5, createTask(waiting = ActivityWaitingReason.PROVIDER, waitingUntil = until))
                .single()
                .waitingUntil shouldBe until
        }

        test("cancelled work disappears without being done") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            steady.cancel("previews")
            steady.at(3, createTask()).single().canCancel shouldBe false
            steady.at(4).shouldBeEmpty()
        }

        test("stopped work disappears without being done") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            steady.at(8, createTask())
            steady.stop("previews")
            steady.at(9).single().state shouldBe ActivityState.RUNNING
            steady.at(11).shouldBeEmpty()
        }

        test("work that goes on soon after it was stopped is done at the end") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            steady.stop("previews")
            steady.at(3).single().state shouldBe ActivityState.RUNNING
            steady.at(4, createTask()).single().state shouldBe ActivityState.RUNNING
            steady.at(5)
            steady.at(7).single().state shouldBe ActivityState.DONE
        }

        test("new work of a cancelled task can be cancelled too, and is done at the end") {
            val steady = SteadyTasks()
            steady.at(0, createTask())
            steady.at(2, createTask())
            steady.cancel("previews")
            // The source doesn't know it yet.
            steady.at(3, createTask()).single().canCancel shouldBe false
            steady.at(4, createTask(canCancel = false)).single().canCancel shouldBe false
            steady.at(5, createTask()).single().canCancel shouldBe true
            steady.at(6)
            steady.at(8).single().state shouldBe ActivityState.DONE
        }

        test("the order is always the same") {
            val steady = SteadyTasks()
            val loudness = createTask(kind = ActivityKind.LOUDNESS)
            val scan = createTask(kind = ActivityKind.SCAN)
            steady.at(0, loudness)
            steady.at(1, loudness, scan)
            steady.at(3, loudness, scan).map { it.kind } shouldBe listOf(ActivityKind.SCAN, ActivityKind.LOUDNESS)
        }

        test("the time that is left is only known after enough work, and never for metadata") {
            fun findTimesLeft(kind: ActivityKind): List<Long?> {
                val steady = SteadyTasks()
                return (0..11).map { done ->
                    steady.at(done * 30, createTask(done = done, total = 100, kind = kind)).singleOrNull()?.secondsLeft
                }
            }
            val times = findTimesLeft(ActivityKind.PREVIEWS)
            times.take(11).filterNotNull().shouldBeEmpty()
            times.last() shouldBe 45 * 60L
            findTimesLeft(ActivityKind.METADATA).filterNotNull().shouldBeEmpty()
        }

        test("the bar of pictures doesn't go back, and starts again for titles") {
            fun pictures(progress: Float) = createTask(total = null, kind = ActivityKind.METADATA).copy(shownProgress = progress)
            val steady = SteadyTasks()
            steady.at(0, pictures(0.2f))
            steady.at(2, pictures(0.5f)).single().progress shouldBe 0.5f
            steady.at(3, pictures(0.4f)).single().progress shouldBe 0.5f
            steady.at(4, createTask(done = 1, kind = ActivityKind.METADATA)).single().progress shouldBe 0.1f
        }
    })
