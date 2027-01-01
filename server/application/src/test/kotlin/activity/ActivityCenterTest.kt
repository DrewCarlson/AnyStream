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

import anystream.models.Permission
import anystream.models.api.ActivityKind
import anystream.models.api.ActivityState
import anystream.models.api.ActivityTask
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.comparables.shouldBeGreaterThan
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class ActivityCenterTest :
    FunSpec({
        test("what changes all the time is published once a second") {
            runTest {
                val source = TestSource()
                val center = createCenter(source)
                val snapshots = mutableListOf<Long>()
                backgroundScope.launch { center.snapshot.collect { snapshots += it.revision } }
                backgroundScope.launch {
                    repeat(1_000) { done ->
                        source.tasks.value = listOf(createTask("previews", ActivityKind.PREVIEWS, done))
                        delay(10.milliseconds)
                    }
                }
                advanceTimeBy(10.seconds)
                center.snapshot.value.tasks
                    .single()
                    .done shouldBeGreaterThan 800
                (snapshots.size <= 11) shouldBe true
                snapshots shouldBe snapshots.sorted().distinct()
            }
        }

        test("work ends without another change of its source, then nothing is published anymore") {
            runTest {
                val source = TestSource()
                val center = createCenter(source)
                source.tasks.value = listOf(createTask("previews", ActivityKind.PREVIEWS))
                advanceTimeBy(5.seconds)
                center.snapshot.value.tasks
                    .single()
                    .state shouldBe ActivityState.RUNNING
                source.tasks.value = emptyList()
                advanceTimeBy(4.seconds)
                center.snapshot.value.tasks
                    .single()
                    .state shouldBe ActivityState.DONE
                advanceTimeBy(6.seconds)
                center.snapshot.value.tasks
                    .shouldBeEmpty()
                val revision = center.snapshot.value.revision
                advanceTimeBy(60.minutes)
                center.snapshot.value.revision shouldBe revision
            }
        }

        test("the pause, the history and files that need attention are part of it") {
            runTest {
                val pause = MutableStateFlow(PauseState())
                val problems = MutableSharedFlow<Unit>()
                var attention = Attention()
                val history = MutableStateFlow<Instant?>(null)
                val center = createCenter(TestSource(), pause, problems, history) { attention }
                advanceTimeBy(1.minutes)
                attention = Attention(3, Instant.fromEpochSeconds(5))
                problems.emit(Unit)
                pause.value = PauseState(isPaused = true)
                advanceTimeBy(7.seconds)
                history.value = Instant.fromEpochSeconds(6)
                advanceTimeBy(2.seconds)
                center.snapshot.value.run {
                    historyAt shouldBe Instant.fromEpochSeconds(6)
                    attentionCount shouldBe 3
                    attentionAt shouldBe Instant.fromEpochSeconds(5)
                    isPaused shouldBe true
                }
            }
        }

        test("users only see what they manage") {
            runTest {
                val source = TestSource()
                val history = MutableStateFlow<Instant?>(Instant.fromEpochSeconds(6))
                val center = createCenter(source, MutableStateFlow(PauseState(isPaused = true)), history = history) { Attention(2) }
                source.tasks.value = listOf(
                    createTask("scan:movies", ActivityKind.SCAN),
                    createTask(METADATA_TASK, ActivityKind.METADATA),
                    createTask("previews", ActivityKind.PREVIEWS),
                    createTask("task:backup", ActivityKind.SERVER_TASK),
                )
                advanceTimeBy(5.seconds)
                val snapshot = center.snapshot.value
                snapshot.visibleTo(setOf(Permission.Global)) shouldBe snapshot
                snapshot
                    .visibleTo(setOf(Permission.ConfigureSystem))
                    .shouldNotBeNull()
                    .tasks.size shouldBe 4
                snapshot.visibleTo(setOf(Permission.ManageCollection)).shouldNotBeNull().run {
                    tasks.map { it.id } shouldBe listOf("scan:movies", METADATA_TASK)
                    attentionCount shouldBe 2
                    isPaused shouldBe false
                    historyAt.shouldBeNull()
                }
                snapshot.visibleTo(setOf(Permission.ViewCollection)).shouldBeNull()
            }
        }

        test("cancelled work disappears, and unknown tasks can't be cancelled") {
            runTest {
                val source = TestSource()
                val center = createCenter(source)
                source.tasks.value = listOf(createTask("scan:movies", ActivityKind.SCAN))
                advanceTimeBy(5.seconds)
                center.cancel("scan:shows") shouldBe false
                center.cancel("scan:movies") shouldBe true
                source.tasks.value = emptyList()
                advanceTimeBy(2.seconds)
                center.snapshot.value.tasks
                    .shouldBeEmpty()
            }
        }

        test("work that its source has stopped disappears without being done") {
            runTest {
                val source = TestSource()
                val center = createCenter(source)
                source.tasks.value = listOf(createTask("downloads", ActivityKind.DOWNLOAD))
                advanceTimeBy(5.seconds)
                center.snapshot.value.tasks
                    .single()
                    .state shouldBe ActivityState.RUNNING
                source.stopped = setOf("downloads")
                source.tasks.value = emptyList()
                advanceTimeBy(5.seconds)
                center.snapshot.value.tasks
                    .shouldBeEmpty()
            }
        }
    })

private class TestSource : ActivitySource {
    override val tasks = MutableStateFlow(emptyList<ActivityTask>())
    var stopped = emptySet<String>()

    override fun hasStopped(taskId: String): Boolean = taskId in stopped

    override suspend fun cancel(taskId: String): CancelResult? = CancelResult.ALL.takeIf { tasks.value.any { it.id == taskId } }
}

private fun createTask(
    id: String,
    kind: ActivityKind,
    done: Int = 0,
) = ActivityTask(
    id = id,
    kind = kind,
    state = ActivityState.RUNNING,
    done = done,
    total = 1_000,
    startedAt = Instant.fromEpochSeconds(0),
)

private fun TestScope.createCenter(
    source: ActivitySource,
    pause: MutableStateFlow<PauseState> = MutableStateFlow(PauseState()),
    problems: MutableSharedFlow<Unit> = MutableSharedFlow(),
    history: MutableStateFlow<Instant?> = MutableStateFlow(null),
    findAttention: suspend () -> Attention = { Attention() },
) = ActivityCenter(
    sources = setOf(source),
    pause = pause,
    historyChangedAt = history,
    problemChanges = problems,
    findAttention = findAttention,
    scope = backgroundScope,
    clock = object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(currentTime)
    },
    timeSource = testTimeSource,
)
