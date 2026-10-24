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
import anystream.library.jobs.*
import anystream.library.workers.LifecyclePublisher
import anystream.models.*
import anystream.models.api.Notification
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import org.jooq.DSLContext

class NotificationProducersTest :
    FunSpec({
        val db: DSLContext by bindTestDatabase()

        test("lifecycle changes invalidate items without a media addition") {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val bus = NotificationBus()
            val publisher = LifecyclePublisher()
            ItemActivityNotifier(publisher, bus, scope)
            try {
                coroutineScope {
                    val notification = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(2_000) { bus.events.first() } }
                    publisher.emit(LifecycleEvent.Discovered(MediaLinkId("unmatched")))
                    notification.await() shouldBe Notification.ItemChanged(MediaLinkId("unmatched"))
                }
            } finally {
                scope.cancel()
            }
        }
        test("processing remains busy until all concurrent jobs end and clears for retry") {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val dao = SqliteJobDao(db)
            val queue = SqliteJobQueue(dao)
            val bus = NotificationBus()
            val events = Channel<Notification>(Channel.UNLIMITED)
            ItemProcessingTracker(queue, dao, bus, scope)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { events.send(it) } }
            try {
                withTimeout(5_000) {
                    val first = dao.enqueue(
                        testNewJobRow(
                            Stage.FETCH_IMAGE,
                            TargetKind.METADATA,
                            "item",
                            "/item",
                            0,
                        ),
                    )
                    val second = dao.enqueue(
                        testNewJobRow(
                            Stage.FETCH_IMAGE,
                            TargetKind.METADATA,
                            "item",
                            "/item",
                            0,
                        ),
                    )
                    queue.claimNext(Stage.FETCH_IMAGE, "one")
                    events.receive() shouldBe Notification.MediaProcessingStarted(MetadataId("item"))
                    queue.claimNext(Stage.FETCH_IMAGE, "two")
                    queue.complete(first)
                    queue.fail(second, "retry")
                    events.receive() shouldBe Notification.MediaProcessingEnded(MetadataId("item"))
                    events.tryReceive().isFailure shouldBe true
                }
            } finally {
                scope.cancel()
            }
        }
        test("media deltas aggregate additions and removals per library") {
            val bus = NotificationBus()
            val notifier = MediaChangeNotifier(bus)
            coroutineScope {
                val notification = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(3_000) { bus.events.first() } }
                notifier.itemAdded(LibraryId("lib"))
                notifier.itemAdded(LibraryId("lib"))
                notifier.itemRemoved(LibraryId("lib"))
                notification.await() shouldBe Notification.MediaChanged(LibraryId("lib"), 2, 1)
            }
        }
        test("folder bursts coalesce without leaving one delayed snapshot per job") {
            val realDao = SqliteJobDao(db)
            val libraries = anystream.db.LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val id = realDao.enqueue(
                testNewJobRow(
                    Stage.DISCOVER,
                    TargetKind.DIRECTORY,
                    directory.id.value,
                    "/movies",
                    0,
                    library.id,
                    directory.id,
                ),
            )
            val row = realDao.get(id)!!
            val snapshot = realDao.folderActivity(library.id, directory.id)!!
            val dao = io.mockk.mockk<JobDao>()
            io.mockk.coEvery { dao.get(id) } returns row
            io.mockk.coEvery { dao.folderActivity(library.id, directory.id) } returns snapshot
            val queueEvents = kotlinx.coroutines.flow.MutableSharedFlow<JobQueueEvent>(extraBufferCapacity = 512)
            val queue = io.mockk.mockk<JobQueue>()
            io.mockk.every { queue.events } returns queueEvents
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val bus = NotificationBus()
            LibraryActivityNotifier(queue, dao, bus, scope)
            val events = Channel<Notification>(Channel.UNLIMITED)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { events.send(it) } }
            try {
                repeat(100) { queueEvents.emit(JobQueueEvent.Enqueued(id, Stage.DISCOVER)) }
                withTimeout(2_000) { events.receive() } shouldBe Notification.LibraryActivityChanged(library.id)
                delay(600)
                events.tryReceive().isFailure shouldBe true
            } finally {
                scope.cancel()
            }
        }
    })
