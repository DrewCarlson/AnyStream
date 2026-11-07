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

        test("lifecycle changes publish the file's current status") {
            val libraries = anystream.db.LibraryDao(db)
            libraries.insertDefaultLibraries()
            val library = libraries.fetchLibraries().first()
            val directory = libraries.insertDirectory(null, library.id, "/movies")
            val link = MediaLink(
                id = MediaLinkId("unmatched"),
                directoryId = directory.id,
                filePath = "/movies/unmatched.mkv",
                mediaKind = MediaKind.MOVIE,
                type = MediaLinkType.LOCAL,
                descriptor = Descriptor.VIDEO,
                createdAt = kotlin.time.Clock.System
                    .now(),
                updatedAt = kotlin.time.Clock.System
                    .now(),
            )
            anystream.db.MediaLinkDao(db).insertLink(link)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val bus = NotificationBus()
            val publisher = LifecyclePublisher()
            LibraryActivityNotifier(SqliteJobDao(db), publisher, libraries, bus, scope)
            try {
                coroutineScope {
                    val notification = async(start = CoroutineStart.UNDISPATCHED) { withTimeout(2_000) { bus.events.first() } }
                    publisher.emit(LifecycleEvent.Discovered(link.id))
                    val item = (notification.await() as Notification.ItemStatusChanged).item
                    item.mediaLinkId shouldBe link.id
                    item.libraryName shouldBe library.name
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
        test("run bursts coalesce into one current snapshot per run") {
            val dao = SqliteJobDao(db)
            val libraries = anystream.db.LibraryDao(db)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            val bus = NotificationBus()
            LibraryActivityNotifier(dao, LifecyclePublisher(), libraries, bus, scope)
            val events = Channel<Notification>(Channel.UNLIMITED)
            scope.launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { events.send(it) } }
            try {
                val root = dao.enqueue(testNewJobRow(Stage.DISCOVER, TargetKind.DIRECTORY, "folder", "/movies", 0))
                repeat(20) {
                    dao.enqueue(testNewJobRow(Stage.IDENTIFY, TargetKind.MEDIA_LINK, "file-$it", "/movies/$it", 0, rootJobId = root))
                }
                val run = (withTimeout(2_000) { events.receive() } as Notification.RunChanged).run
                run.rootJobId shouldBe root.value
                run.totalDescendants shouldBe 21
                delay(600)
                events.tryReceive().isFailure shouldBe true
            } finally {
                scope.cancel()
            }
        }
    })
