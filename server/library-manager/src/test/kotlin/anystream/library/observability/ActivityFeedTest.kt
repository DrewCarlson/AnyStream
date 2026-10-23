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
package anystream.library.observability

import anystream.commands.LifecycleEvent
import anystream.db.bindTestDatabase
import anystream.library.jobs.JobQueueEvent
import anystream.library.jobs.testNewJobRow
import anystream.library.jobs.SqliteJobDao
import anystream.library.jobs.SqliteJobQueue
import anystream.library.jobs.TargetKind
import anystream.library.workers.LifecyclePublisher
import anystream.models.MediaLinkId
import anystream.models.Stage
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.jooq.DSLContext
import kotlin.time.Duration

/**
 * `ActivityFeed` merges `LifecyclePublisher` and `JobQueue` event streams
 * into one `SharedFlow<ActivityEvent>` with `replay = 0`. The collector
 * must be live before the producer fires, so each test uses
 * [kotlinx.coroutines.flow.onSubscription] to signal readiness.
 *
 * No `runBlocking`; Kotest test bodies are already coroutine scopes.
 */
class ActivityFeedTest :
    FunSpec({

        val db: DSLContext by bindTestDatabase()

        test("merged feed surfaces both lifecycle and job-queue events")
            .config(timeout = Duration.parse("10s")) {
                val publisher = LifecyclePublisher()
                val dao = SqliteJobDao(db)
                val queue = SqliteJobQueue(dao)
                val feed = ActivityFeed(
                    publisher,
                    queue,
                    ScanProgressBroadcaster(queue, dao),
                    ItemUpdateBroadcaster(publisher, dao),
                    TaskUpdateBroadcaster(queue, dao),
                )

                coroutineScope {
                    val ready = CompletableDeferred<Unit>()
                    val collector = async {
                        feed.events
                            .onSubscription { ready.complete(Unit) }
                            .take(2)
                            .toList()
                    }
                    ready.await()
                    // The merged stream uses SharingStarted.Eagerly, but the
                    // upstream subscriptions are still hooked asynchronously on
                    // the feed's internal scope. A short delay lets that hookup
                    // settle before we trigger replay = 0 emissions.
                    delay(100)

                    publisher.emit(LifecycleEvent.Discovered(MediaLinkId("ml-1")))
                    queue.submit(
                        testNewJobRow(
                            stage = Stage.DISCOVER,
                            targetKind = TargetKind.LIBRARY,
                            targetId = "lib-1",
                            targetPath = "/lib-1",
                            nextAttemptAt = 0,
                        ),
                    )

                    val received = collector.await()
                    received.size shouldBe 2

                    val lifecycle = received
                        .firstOrNull { it is ActivityEvent.Lifecycle }
                        .shouldBeInstanceOf<ActivityEvent.Lifecycle>()
                    lifecycle.event.shouldBeInstanceOf<LifecycleEvent.Discovered>()
                    lifecycle.event.mediaLinkId shouldBe MediaLinkId("ml-1")

                    val job = received
                        .firstOrNull { it is ActivityEvent.JobQueue }
                        .shouldBeInstanceOf<ActivityEvent.JobQueue>()
                    job.event.shouldBeInstanceOf<JobQueueEvent.Enqueued>()
                }
            }
    })
