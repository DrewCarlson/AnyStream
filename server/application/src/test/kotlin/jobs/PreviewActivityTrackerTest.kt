/*
 * AnyStream
 * Copyright (C) 2022 AnyStream Maintainers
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

import anystream.library.observability.NotificationBus
import anystream.models.LibraryId
import anystream.models.MediaLinkId
import anystream.models.api.Notification
import anystream.models.api.PreviewActivityView
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel

class PreviewActivityTrackerTest :
    FunSpec({
        val item = PreviewActivityView(MediaLinkId("video"), LibraryId("library"), "Movies", "Movie.mp4", 1L)

        test("previews appear immediately, notify subscribers and disappear on completion") {
            coroutineScope {
                val bus = NotificationBus()
                val tracker = PreviewActivityTracker(bus)
                val events = Channel<Notification>(Channel.UNLIMITED)
                val collector = launch(start = CoroutineStart.UNDISPATCHED) { bus.events.collect { events.send(it) } }
                try {
                    tracker.track(item) {
                        tracker.snapshot() shouldBe listOf(item)
                        withTimeout(2_000) { events.receive() } shouldBe Notification.LibraryActivityChanged(item.libraryId)
                    }
                    tracker.snapshot() shouldBe emptyList()
                    withTimeout(2_000) { events.receive() } shouldBe Notification.LibraryActivityChanged(item.libraryId)
                } finally {
                    collector.cancelAndJoin()
                }
            }
        }

        test("duplicate requests share the running preview and other files remain independent") {
            val tracker = PreviewActivityTracker(NotificationBus())
            tracker.track(item) {
                tracker.track(item) { error("Duplicate preview started") }
                val other = item.copy(mediaLinkId = MediaLinkId("other"))
                tracker.track(other) { tracker.snapshot() shouldBe listOf(item, other) }
                tracker.snapshot() shouldBe listOf(item)
            }
            tracker.snapshot() shouldBe emptyList()
        }

        test("failed and cancelled previews leave no stale activity and can be retried") {
            val tracker = PreviewActivityTracker(NotificationBus())
            runCatching { tracker.track(item) { error("Failed") } }.isFailure shouldBe true
            tracker.snapshot() shouldBe emptyList()
            coroutineScope {
                val worker = launch(start = CoroutineStart.UNDISPATCHED) { tracker.track(item) { awaitCancellation() } }
                tracker.snapshot() shouldBe listOf(item)
                worker.cancelAndJoin()
            }
            tracker.snapshot() shouldBe emptyList()
            tracker.track(item) { tracker.snapshot() shouldBe listOf(item) }
            tracker.snapshot() shouldBe emptyList()
        }
    })
