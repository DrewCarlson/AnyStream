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
package anystream.jobs

import anystream.models.MediaLinkId
import anystream.models.api.ActivityWaitingReason
import io.kotest.assertions.nondeterministic.eventually
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContainExactly
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class BackgroundQueueTest :
    FunSpec({
        test("what changes while it is processed is processed again, without waiting for the other workers") {
            val pending = CopyOnWriteArrayList(listOf("slow", "changed"))
            val processed = CopyOnWriteArrayList<String>()
            val canFinishSlow = CompletableDeferred<Unit>()
            val canFinishChanged = CompletableDeferred<Unit>()
            val queue = BackgroundQueue(
                name = "test",
                idOf = { item: String -> item },
                findAll = { pending.toList() },
                isEnabled = { true },
                isPending = { it in pending },
            ).apply { minListInterval = 0.seconds }
            coroutineScope {
                val job = launch(Dispatchers.IO) {
                    queue.run(workers = 3) {
                        queue.processNext { item ->
                            pending -= item
                            processed += item
                            when (item) {
                                "slow" -> canFinishSlow.await()
                                "changed" -> canFinishChanged.await()
                            }
                        }
                    }
                }
                eventually(5.seconds) { processed.sorted() shouldContainExactly listOf("changed", "slow") }
                pending += listOf("changed", "new")
                queue.wakeUp()
                // The third worker passes over the changed one.
                eventually(5.seconds) { processed.drop(2) shouldContainExactly listOf("new") }
                canFinishChanged.complete(Unit)
                eventually(5.seconds) { processed.drop(2) shouldContainExactly listOf("new", "changed") }
                job.cancelAndJoin()
            }
        }

        test("the amounts are right when several workers process files, and when items are found, done already or fail") {
            val found = CopyOnWriteArrayList((1..100).toList())
            val done = CopyOnWriteArrayList(listOf(98, 99))
            val canContinue = CompletableDeferred<Unit>()
            val canEnd = CompletableDeferred<Unit>()
            val queue = BackgroundQueue(
                name = "test",
                idOf = { item: Int -> item },
                findAll = { found.toList() },
                isEnabled = { true },
                isPending = { it !in done },
            ).apply { minListInterval = 0.seconds }
            coroutineScope {
                val job = launch(Dispatchers.IO) {
                    queue.run(workers = 4) {
                        queue.processNext { item ->
                            queue.reading("$item") {
                                (if (item <= 100) canContinue else canEnd).await()
                                done += item
                                queue.count(item, isSuccessful = item != 50)
                            }
                        }
                    }
                }
                eventually(5.seconds) { queue.state.value.let { Triple(it.done, it.total, it.current.size) } shouldBe Triple(0, 98, 4) }
                found += (101..104).toList()
                found -= 97
                queue.wakeUp()
                eventually(5.seconds) { queue.state.value.total shouldBe 101 }
                canContinue.complete(Unit)
                eventually(5.seconds) { queue.state.value.let { Triple(it.done, it.total, it.current.size) } shouldBe Triple(97, 101, 4) }
                canEnd.complete(Unit)
                eventually(5.seconds) { queue.state.value shouldBe BackgroundState(succeeded = 100, failed = 1) }
                job.cancelAndJoin()
            }
        }

        test("an obstacle only stops what isn't urgent, and what is left stays known") {
            val pending = CopyOnWriteArrayList(listOf("a", "b"))
            val urgent = CopyOnWriteArrayList<String>()
            var obstacle: ActivityWaitingReason? = ActivityWaitingReason.DISK_FULL
            val queue = BackgroundQueue(
                name = "test",
                idOf = { item: String -> item },
                findAll = { pending.toList() },
                isEnabled = { true },
                isPending = { it in pending },
                amountOf = { 2 },
                findObstacle = { obstacle },
            )
            coroutineScope {
                val job = launch(Dispatchers.IO) {
                    queue.run(workers = 1) {
                        queue.processNext({ urgent.firstOrNull() }) { item ->
                            pending -= item
                            urgent -= item
                            queue.count(item, isSuccessful = true)
                        }
                    }
                }
                eventually(5.seconds) {
                    queue.state.value.run { total to waiting } shouldBe (4 to ActivityWaitingReason.DISK_FULL)
                }
                urgent += "b"
                queue.wakeUp()
                eventually(5.seconds) { pending shouldContainExactly listOf("a") }
                eventually(5.seconds) { queue.state.value.run { checkNotNull(total) - done } shouldBe 2 }
                obstacle = null
                queue.onObstacleChanged()
                eventually(5.seconds) { queue.state.value.startedAt shouldBe null }
                queue.state.value.succeeded shouldBe 2
                job.cancelAndJoin()
            }
        }

        test("the work waits for the next attempt when everything fails, and is only over when it is done") {
            runTest {
                val pending = (1..5).toMutableList()
                val attempts = mutableListOf<Int>()
                var isBroken = true
                val queue = BackgroundQueue(
                    name = "test",
                    idOf = { item: Int -> item },
                    findAll = { pending.toList() },
                    isEnabled = { true },
                ).apply { minListInterval = 0.seconds }
                backgroundScope.launch {
                    queue.run(workers = 1) {
                        queue.processNext { item ->
                            attempts += item
                            if (isBroken) throw IOException("Broken")
                            pending -= item
                            queue.count(item, isSuccessful = true)
                        }
                    }
                }
                runCurrent()
                repeat(2) {
                    queue.state.value.run {
                        done to total shouldBe (0 to 5)
                        waiting shouldBe ActivityWaitingReason.SCHEDULE
                        waitingUntil.shouldNotBeNull()
                    }
                    advanceTimeBy(15.minutes)
                    runCurrent()
                }
                attempts shouldBe listOf(1, 2, 3, 4, 5, 1, 2, 3, 4)

                isBroken = false
                advanceTimeBy(15.minutes)
                runCurrent()
                queue.state.value shouldBe BackgroundState(succeeded = 5)
            }
        }

        test("items that always fail don't keep the others from their turn") {
            runTest {
                val pending = (1..5).toMutableList()
                val attempts = mutableListOf<Int>()
                val queue = BackgroundQueue(
                    name = "test",
                    idOf = { item: Int -> item },
                    findAll = { pending.toList() },
                    isEnabled = { true },
                ).apply { minListInterval = 0.seconds }
                backgroundScope.launch {
                    queue.run(workers = 1) {
                        queue.processNext { item ->
                            attempts += item
                            if (item <= 3) throw IOException("Broken")
                            pending -= item
                            queue.count(item, isSuccessful = true)
                        }
                    }
                }
                runCurrent()
                attempts shouldBe listOf(1, 2, 3)

                advanceTimeBy(15.minutes)
                runCurrent()
                attempts shouldBe listOf(1, 2, 3, 4, 5, 1, 2, 3)
                queue.state.value.run { succeeded to waiting } shouldBe (2 to ActivityWaitingReason.SCHEDULE)

                pending += 6
                advanceTimeBy(15.minutes)
                runCurrent()
                attempts.takeLast(4) shouldBe listOf(6, 1, 2, 3)
            }
        }

        test("a new stretch of work starts at 0") {
            val meter = WorkMeter()
            meter.update(left = 2, current = listOf("a"))
            meter.update(left = 1, result = true)
            meter.state.value.run { Triple(done, total, succeeded) } shouldBe Triple(1, 2, 1)
            meter.update(left = 0, canFindMore = true, result = false)
            meter.state.value.run { done to total } shouldBe (2 to 2)
            meter.update(left = 0)
            meter.state.value shouldBe BackgroundState(succeeded = 1, failed = 1)
            meter.update(left = 5, isTotalKnown = false)
            meter.state.value.run { done to total } shouldBe (0 to null)
        }

        test("many files that succeed don't push out those that failed") {
            val meter = WorkMeter()

            fun finish(
                name: String,
                isSuccessful: Boolean,
            ) = meter.update(left = 1, result = isSuccessful, file = MediaLinkId(name))

            fun names() =
                meter.state.value.finished
                    .map { it.id.value }
            finish("broken", isSuccessful = false)
            repeat(150) { finish("good $it", isSuccessful = true) }
            names() shouldBe listOf("broken") + (50..149).map { "good $it" }
            repeat(150) { finish("bad $it", isSuccessful = false) }
            names() shouldBe (50..149).map { "good $it" } + (50..149).map { "bad $it" }
        }

        test("discs are named after their folder") {
            fileNameOf("/movies/Movie (2000)/Movie.mkv") shouldBe "Movie.mkv"
            fileNameOf("D:\\movies\\Movie (2000)\\VIDEO_TS") shouldBe "Movie (2000)"
            fileNameOf("Movie.mkv") shouldBe "Movie.mkv"
        }
    })
