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
package anystream.client.downloads

import anystream.client.json
import anystream.models.MediaLinkId
import anystream.models.api.PlaybackProgress
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TestTimeSource

class OfflineProgressTest :
    FunSpec({
        val file = MediaLinkId("link")
        val start = Instant.parse("2026-01-01T10:00:00Z")

        class Fixture(
            position: Duration = Duration.ZERO,
            current: PlaybackProgress? = null,
        ) {
            val time = TestTimeSource()
            var now = start
            val recorder = OfflineRecorder(
                mediaLinkId = file,
                runtime = 100.minutes,
                position = position,
                current = current,
                clock = object : Clock {
                    override fun now() = this@Fixture.now
                },
                timeSource = time,
            )
            var position = position

            fun advance(duration: Duration) {
                time += duration
                now += duration
            }

            fun play(
                duration: Duration,
                speed: Int = 1,
            ): PlaybackProgress? {
                var last: PlaybackProgress? = null
                repeat(duration.inWholeSeconds.toInt()) {
                    advance(1.seconds)
                    position += 1.seconds * speed
                    last = recorder.update(position)
                }
                return last
            }

            fun seek(position: Duration): PlaybackProgress? {
                this.position = position
                return recorder.update(position)
            }
        }

        test("only the time while it plays counts") {
            with(Fixture(10.minutes)) {
                recorder.update(10.minutes).shouldBeNull()
                val first = play(1.minutes)!!
                first.startedAt shouldBe start
                first.position shouldBe 11.minutes
                advance(5.minutes)
                seek(50.minutes)
                seek(20.minutes)
                val last = play(1.minutes, speed = 2)!!
                last.position shouldBe 22.minutes
                last.startedAt shouldBe start
                last.updatedAt shouldBe now
                // Seeking counts as a moment of playing at most.
                (last.watched - 2.minutes in Duration.ZERO..15.seconds) shouldBe true
            }
        }

        test("what was watched to the end is a new entry when it is started again") {
            with(Fixture(88.minutes)) {
                val finished = play(3.minutes)!!
                finished.isComplete shouldBe true
                val again = seek(Duration.ZERO)!!
                again.startedAt shouldBe now
                play(1.minutes)!!.run { startedAt to position } shouldBe (again.startedAt to 1.minutes)
            }
            // Only looking at the end isn't watching it.
            with(Fixture(10.minutes)) {
                val first = play(1.minutes)!!
                seek(95.minutes)
                seek(11.minutes)!!.startedAt shouldBe first.startedAt
            }
        }

        test("going on after a long pause is a new entry") {
            with(Fixture()) {
                val first = play(2.minutes)!!
                advance(20.minutes)
                play(1.minutes)!!.startedAt shouldBe first.startedAt
                advance(2.hours)
                val later = play(1.minutes)!!
                (later.startedAt >= start + 2.hours) shouldBe true
                later.watched shouldBe 1.minutes
            }
            // The credits after a pause still belong to what was finished before it.
            with(Fixture(96.minutes)) {
                val finished = play(1.minutes)!!
                advance(2.hours)
                play(1.minutes)!!.startedAt shouldBe finished.startedAt
            }
        }

        test("a clock that is set back makes nothing older") {
            with(Fixture()) {
                val first = play(1.minutes)!!
                now -= 5.hours
                play(1.minutes)!!.updatedAt shouldBe first.updatedAt
            }
        }

        test("an entry continues after a break until it is complete or too old") {
            val entry = PlaybackProgress(file, start, start + 5.minutes, 5.minutes, 100.minutes, 5.minutes)
            var progress = OfflineProgress().with(entry)
            progress = json.decodeFromString(json.encodeToString(progress))
            progress.positionOf(file) shouldBe 5.minutes
            val sent = progress.markSent(listOf(entry), start + 10.minutes)
            sent.unsent shouldBe emptyList()
            sent.positionOf(file) shouldBe 5.minutes
            sent.findContinuable(file, start + 20.minutes) shouldBe entry
            sent.findContinuable(file, start + 2.hours).shouldBeNull()
            sent.findContinuable(MediaLinkId("other"), start).shouldBeNull()

            with(Fixture(5.minutes, entry)) {
                recorder.update(5.minutes).shouldBeNull()
                val grown = play(1.minutes).shouldNotBeNull()
                grown.startedAt shouldBe entry.startedAt
                grown.watched shouldBe 6.minutes
                sent.with(grown).unsent shouldBe listOf(grown)
            }

            val complete = entry.copy(position = 95.minutes)
            OfflineProgress().with(entry).with(complete).run {
                entries.size shouldBe 1
                positionOf(file).shouldBeNull()
                findContinuable(file, start).shouldBeNull()
                markSent(listOf(complete), start).positionOf(file).shouldBeNull()
            }
        }

        test("what was started again after it was finished keeps its position") {
            val finished = PlaybackProgress(file, start, start + 5.minutes, 95.minutes, 100.minutes, 5.minutes)
            val again = PlaybackProgress(file, start + 10.minutes, start + 20.minutes, 10.minutes, 100.minutes, 10.minutes)
            val finishedAgain = again.copy(position = 96.minutes)
            listOf(again to 10.minutes, finishedAgain to null).forEach { (last, position) ->
                val progress = OfflineProgress().with(finished).with(last)
                listOf(listOf(finished, last), listOf(last, finished)).forEach { sent ->
                    progress.markSent(sent, start + 20.minutes).positionOf(file) shouldBe position
                }
            }
        }

        test("what grows while it is sent has to be sent again") {
            val entry = PlaybackProgress(file, start, start + 5.minutes, 5.minutes, 100.minutes, 5.minutes)
            val grown = entry.copy(updatedAt = start + 6.minutes, position = 6.minutes)
            val progress = OfflineProgress().with(entry).with(grown).markSent(listOf(entry), start + 6.minutes)
            progress.unsent shouldBe listOf(grown)
            progress.positionOf(file) shouldBe 6.minutes
        }
    })
