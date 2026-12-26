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
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class PreviewActivityTrackerTest :
    FunSpec({
        val item = PreviewActivityView(MediaLinkId("video"), LibraryId("library"), "Movies", "Movie.mp4", 1L)

        test("subscribers hear about changes right away, but at most once a second") {
            runTest {
                val bus = NotificationBus()
                val tracker = PreviewActivityTracker(bus, backgroundScope)
                val events = mutableListOf<Pair<Long, List<PreviewActivityView>>>()
                backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) {
                    bus.events.collect { events += currentTime to (it as Notification.PreviewsChanged).previews }
                }
                repeat(15) { index ->
                    tracker.track(item.copy(mediaLinkId = MediaLinkId("$index"))) { delay(100.milliseconds) }
                }
                advanceTimeBy(5.seconds)
                events.first().run { first to second.size } shouldBe (0L to 1)
                events.zipWithNext { (first), (second) -> second - first >= 1000 }.all { it } shouldBe true
                events.last().second shouldBe emptyList()
            }
        }

        test("duplicate requests share the running preview and other files remain independent") {
            runTest {
                val tracker = PreviewActivityTracker(NotificationBus(), backgroundScope)
                tracker.track(item) {
                    tracker.track(item) { error("Duplicate preview started") }
                    val other = item.copy(mediaLinkId = MediaLinkId("other"))
                    tracker.track(other) { tracker.snapshot() shouldBe listOf(item, other) }
                    tracker.snapshot() shouldBe listOf(item)
                }
                tracker.snapshot() shouldBe emptyList()
            }
        }

        test("failed and cancelled previews leave no stale activity and can be retried") {
            runTest {
                val tracker = PreviewActivityTracker(NotificationBus(), backgroundScope)
                runCatching { tracker.track(item) { error("Failed") } }.isFailure shouldBe true
                tracker.snapshot() shouldBe emptyList()
                val worker = launch(start = CoroutineStart.UNDISPATCHED) { tracker.track(item) { awaitCancellation() } }
                tracker.snapshot() shouldBe listOf(item)
                worker.cancelAndJoin()
                tracker.snapshot() shouldBe emptyList()
                tracker.track(item) { tracker.snapshot() shouldBe listOf(item) }
                tracker.snapshot() shouldBe emptyList()
            }
        }
    })
