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
package anystream.presentation.server

import anystream.models.MetadataId
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.SessionGraph
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class PlayingTextTest :
    FunSpec({
        val alex = UserPublic(UserId("alex"), "alex", "Alex")
        val mia = UserPublic(UserId("mia"), "mia", "Mia")
        val now = Instant.fromEpochSeconds(1_000_000)
        val session = PlayingSession(
            id = PlaybackSessionId("a"),
            user = mia,
            title = "Hidden Garden",
            metadataId = MetadataId("garden"),
            method = "Transcoding",
            isConverted = true,
            quality = "Bandwidth limit",
            position = 37.minutes,
            runtime = 2.hours,
            device = "iPad",
            isRemote = true,
            startedAt = now - 40.minutes,
            bandwidth = 8_000_000,
        )
        val direct = session.copy(id = PlaybackSessionId("b"), isConverted = false, startedAt = now, bandwidth = null)

        test("a card is read out in sentences") {
            session.spokenText(session.position) shouldBe
                "Hidden Garden. Mia on iPad, outside the home network. Transcoding, bandwidth limit. 1 hour 23 minutes left"
            val paused = session.copy(isPaused = true, isRemote = false, isConverted = false, method = "Direct play", quality = "1080p")
            paused.spokenText(119.minutes) shouldBe "Hidden Garden. Mia on iPad. Paused. Direct play, 1080p. 1 minute left"
            session.copy(runtime = null, method = null).spokenText(1.minutes) shouldBe
                "Hidden Garden. Mia on iPad, outside the home network"
        }

        test("the end of a card tells the time that is left, or why nothing moves") {
            session.stateLabel(119.minutes) shouldBe "−1:00"
            session.copy(isPaused = true).stateLabel(1.minutes) shouldBe "Paused"
            session.copy(isBuffering = true).stateLabel(1.minutes) shouldBe "Buffering"
            session.copy(runtime = null).stateLabel(1.minutes).shouldBeNull()
            session.copy(runtime = 52.minutes).positionLabel(21.minutes) shouldBe "Playing · 21:00 of 52:00"
        }

        test("the summary counts streams, and leaves out what isn't known") {
            playingSummary(emptyList()).shouldBeNull()
            playingSummary(listOf(direct)) shouldBe "1 stream"
            playingSummary(listOf(direct, session, session)) shouldBe "3 streams · 2 transcoding · 16 Mbps"
        }

        test("who watches together shares a card, the one of who started it") {
            val first = session.copy(user = alex, group = listOf(alex, mia))
            val second = direct.copy(group = listOf(mia, alex))
            val alone = direct.copy(id = PlaybackSessionId("c"))
            listOf(second, first, alone).toCards() shouldBe listOf(alone, first)
            first.people shouldBe "Alex with Mia"
            first.peopleTogether shouldBe "Alex and Mia, watching together"
            alone.peopleTogether shouldBe "Mia"
            listOf(second, first, alone).togetherWith(first) shouldBe listOf(second)
            // On something else it is a stream of its own.
            listOf(second.copy(metadataId = MetadataId("other")), first).toCards() shouldHaveSize 2
        }

        test("the position goes on by itself and doesn't jump back a little") {
            val clock = PlayingClock(10.seconds)
            repeat(4) { clock.tick() }
            clock.shown shouldBe 14.seconds
            clock.report(12.seconds)
            clock.shown shouldBe 14.seconds
            clock.tick()
            clock.shown shouldBe 14.seconds
            repeat(2) { clock.tick() }
            clock.shown shouldBe 15.seconds
            clock.report(10.seconds)
            clock.shown shouldBe 10.seconds
            clock.report(1.minutes)
            clock.shown shouldBe 1.minutes
        }

        test("the start is told in minutes and hours") {
            startedAgo(now - 20.seconds, now) shouldBe "just now"
            startedAgo(now - 21.minutes, now) shouldBe "21 min ago"
            startedAgo(now - 2.hours, now) shouldBe "2 hr ago"
            startedAgo(now - 125.minutes, now) shouldBe "2 hr 5 min ago"
        }

        test("the bandwidth has a round scale and names each value") {
            val values = List(13) { if (it == 12) 8_000_000L else 4_000_000L }
            val graph = PlayingGraph.ofBandwidth(SessionGraph(5.seconds, values)).shouldNotBeNull()
            graph.topLabel shouldBe "10"
            graph.middleLabel shouldBe "5"
            graph.realTime.shouldBeNull()
            graph.isTooSlow shouldBe false
            graph.latest shouldBe "8 Mbps"
            graph.point(12) shouldBe GraphPoint(1f, .8f)
            graph.lines.single() shouldHaveSize 13
            graph.rows shouldBe listOf("Now" to "8 Mbps", "1 min ago" to "4 Mbps")
            graph.timeLabel(11) shouldBe "5 sec ago"
            graph.indexAt(1f) shouldBe 12
            graph.indexAt(0f) shouldBe 0
            graph.summary shouldBe "Last 8 Mbps, between 4 Mbps and 8 Mbps in the last 2 minutes"
            PlayingGraph.ofBandwidth(SessionGraph(5.seconds)).shouldBeNull()
        }

        test("the speed ends where nothing was transcoded, and warns below real time") {
            fun graph(vararg speed: Float?) = PlayingGraph.ofSpeed(SessionGraph(5.seconds, List(speed.size) { 0L }, speed.toList()))
            graph(null, null).shouldBeNull()
            val slow = graph(3f, null, 1.5f, .8f).shouldNotBeNull()
            slow.lines.map { it.size } shouldBe listOf(1, 2)
            slow.topLabel shouldBe "4"
            slow.realTime shouldBe .25f
            slow.isTooSlow shouldBe true
            slow.latest shouldBe "0.8×"
            slow.valueLabel(1) shouldBe "Nothing to transcode"
            val finished = graph(.8f, null).shouldNotBeNull()
            finished.isTooSlow shouldBe false
            finished.topLabel shouldBe "2"
        }
    })
