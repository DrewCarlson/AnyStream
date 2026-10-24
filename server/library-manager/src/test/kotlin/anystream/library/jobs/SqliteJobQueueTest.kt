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
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.jooq.DSLContext

/**
 * `SqliteJobQueue` exposes events through a `MutableSharedFlow` with
 * `replay = 0`. Subscribers only see events emitted **after** they have
 * actually started collecting. Each test uses [Flow.onSubscription] to
 * signal a `CompletableDeferred` when the downstream collector is live,
 * then awaits that signal before triggering the action that should fire
 * events. No `runBlocking`; Kotest test bodies are already a coroutine
 * scope, so use `coroutineScope` and `async` directly.
 */
class SqliteJobQueueTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()
        lateinit var queue: SqliteJobQueue

        beforeTest {
            queue = SqliteJobQueue(SqliteJobDao(db))
        }

        fun newRow() =
            testNewJobRow(
                stage = Stage.DISCOVER,
                targetKind = TargetKind.LIBRARY,
                targetId = "t1",
                targetPath = "/lib_a",
                nextAttemptAt = 0,
            )

        test("submit emits Enqueued") {
            coroutineScope {
                val ready = CompletableDeferred<Unit>()
                val collector = async {
                    queue.events.onSubscription { ready.complete(Unit) }.first()
                }
                ready.await()
                val id = queue.submit(newRow())
                val event = collector.await()
                event.shouldBeInstanceOf<JobQueueEvent.Enqueued>()
                event.jobId shouldBe id
                event.stage shouldBe Stage.DISCOVER
            }
        }

        test("claim and complete emit corresponding events") {
            val id = queue.submit(newRow())
            coroutineScope {
                val ready = CompletableDeferred<Unit>()
                val collector = async {
                    queue.events
                        .onSubscription { ready.complete(Unit) }
                        .take(2)
                        .toList()
                }
                ready.await()
                val claimed = queue.claimNext(Stage.DISCOVER, "w-1")
                claimed.shouldNotBeNull().row.id shouldBe id
                queue.complete(id)
                val events = collector.await()
                events[0].shouldBeInstanceOf<JobQueueEvent.Claimed>()
                events[1].shouldBeInstanceOf<JobQueueEvent.Completed>()
                events[1].job.shouldNotBeNull().id shouldBe id
                SqliteJobDao(db).get(id) shouldBe null
            }
        }

        test("fail emits Failed event") {
            val id = queue.submit(newRow())
            queue.claimNext(Stage.DISCOVER, "w-1")
            coroutineScope {
                val ready = CompletableDeferred<Unit>()
                val collector = async {
                    queue.events.onSubscription { ready.complete(Unit) }.first()
                }
                ready.await()
                queue.fail(id, "boom")
                val event = collector.await()
                event.shouldBeInstanceOf<JobQueueEvent.Failed>()
                event.jobId shouldBe id
                event.error shouldBe "boom"
            }
        }

        test("cancel emits Cancelled event") {
            val id = queue.submit(newRow())
            coroutineScope {
                val ready = CompletableDeferred<Unit>()
                val collector = async {
                    queue.events.onSubscription { ready.complete(Unit) }.first()
                }
                ready.await()
                queue.cancel(id)
                val event = collector.await()
                event.shouldBeInstanceOf<JobQueueEvent.Cancelled>()
                event.jobId shouldBe id
            }
        }
    })
