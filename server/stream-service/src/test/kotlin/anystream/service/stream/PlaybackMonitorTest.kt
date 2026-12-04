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
package anystream.service.stream

import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TestTimeSource

private class FakePlayer(
    id: String,
    file: String = "file",
    override var isPaused: Boolean? = null,
) : ObservedPlayer {
    override val id = PlaybackSessionId(id)
    override var isWatched = false
    override var state = PlaybackState(
        id = PlaybackStateId(id),
        mediaLinkId = MediaLinkId(file),
        metadataId = MetadataId(file),
        userId = UserId("user"),
        position = Duration.ZERO,
        runtime = 100.minutes,
        createdAt = Clock.System.now(),
        updatedAt = Clock.System.now(),
    )
}

class PlaybackMonitorTest :
    FunSpec({
        /** Looks at the players every 2 seconds, those who play move on. */
        class Observer {
            private val time = TestTimeSource()
            private val monitor = PlaybackMonitor()

            fun observe(
                vararg players: FakePlayer,
                duration: Duration = 2.seconds,
                isMoving: Boolean = true,
            ): List<String> =
                List((duration / 2.seconds).toInt()) {
                    time += 2.seconds
                    if (isMoving) players.forEach { it.state = it.state.copy(position = it.state.position + 2.seconds) }
                    monitor.update(players.toList(), time.markNow()).map { "${it.id} ${it.change}" }
                }.flatten()
        }

        test("a playback starts, is paused, continues and stops") {
            val observer = Observer()
            val player = FakePlayer("a", isPaused = false)
            observer.observe(player, duration = 10.seconds) shouldBe listOf("a STARTED")
            player.isPaused = true
            observer.observe(player) shouldBe listOf("a PAUSED")
            observer.observe(player, duration = 60.seconds, isMoving = false).shouldBeEmpty()
            player.isPaused = false
            observer.observe(player) shouldBe listOf("a RESUMED")
            observer.observe(duration = 20.seconds) shouldBe listOf("a STOPPED")
        }

        test("a failed start is not told") {
            val observer = Observer()
            observer.observe(FakePlayer("a")).shouldBeEmpty()
            observer.observe(duration = 20.seconds).shouldBeEmpty()
        }

        test("another quality is the same playback, another title is not") {
            val observer = Observer()
            observer.observe(FakePlayer("a"), duration = 10.seconds) shouldBe listOf("a STARTED")
            observer.observe(FakePlayer("b"), duration = 10.seconds).shouldBeEmpty()
            observer.observe(FakePlayer("c", "next"), duration = 20.seconds) shouldBe listOf("c STARTED", "a STOPPED")
        }

        test("a player that doesn't tell is paused when it no longer moves") {
            val observer = Observer()
            val player = FakePlayer("a")
            observer.observe(player, duration = 10.seconds) shouldBe listOf("a STARTED")
            observer.observe(player, duration = 10.seconds, isMoving = false).shouldBeEmpty()
            observer.observe(player, duration = 10.seconds, isMoving = false) shouldBe listOf("a PAUSED")
            observer.observe(player) shouldBe listOf("a RESUMED")
        }

        test("a title is told as watched when its playback stops") {
            val observer = Observer()
            val player = FakePlayer("a")
            observer.observe(player, duration = 10.seconds)
            player.isWatched = true
            observer.observe(duration = 20.seconds) shouldBe listOf("a STOPPED", "a WATCHED")
        }
    })
