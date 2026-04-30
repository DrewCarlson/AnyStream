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
            NewJobRow(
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
