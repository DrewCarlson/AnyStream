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
package anystream.ui.server

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import anystream.models.PlaybackSessionId
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.SessionGraph
import anystream.presentation.server.PlayingDetail
import anystream.presentation.server.PlayingDetailsModel
import anystream.presentation.server.PlayingGraph
import anystream.presentation.server.PlayingSession
import anystream.ui.ScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class PlayingDetailsScreenTest :
    FunSpec({
        val session = PlayingSession(
            id = PlaybackSessionId("a"),
            user = UserPublic(UserId("lea"), "lea", "Lea"),
            title = "Show",
            subtitle = "S1 E3 · Pilot",
            method = "Transcoding",
            isConverted = true,
            quality = "Bandwidth limit",
            reasonTitle = "Bandwidth limit",
            reason = "It's over the bandwidth limit.",
            position = 10.minutes,
            runtime = 40.minutes,
            isPaused = true,
            device = "Living room",
            app = "Android TV",
            isRemote = true,
            transcoder = "Hardware (NVENC)",
            details = listOf(
                PlayingDetail("Video", "HEVC 4K HDR10", "H.264 1080p"),
                PlayingDetail("Audio", "AAC Stereo", "AAC Stereo"),
            ),
            canControl = true,
        )
        val graph = SessionGraph(5.seconds, listOf(4_000_000, 8_000_000), listOf(2.5f, .8f))

        test("a stream is resumed and stopped with the remote control") {
            val done = mutableListOf<String>()
            val model = PlayingDetailsModel(
                session = session,
                bandwidth = PlayingGraph.ofBandwidth(graph),
                speed = PlayingGraph.ofSpeed(graph),
                onPause = { done += "pause" },
                onResume = { done += "resume" },
                onStop = { done += "stop $it" },
            )
            ScreenFixture { PlayingDetailsScreen(model) }.use { screen ->
                screen.focused shouldBe "Resume"
                screen.press(Key.DirectionCenter)
                screen.moveTo("Stop", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Stop Show?"
                // Pressing twice doesn't stop it.
                screen.focused shouldBe "Message (optional)"
                done shouldBe listOf("resume")
                screen.moveTo("Stop", Key.DirectionDown)
                screen.press(Key.DirectionCenter)
                done shouldBe listOf("resume", "stop null")
            }
        }

        test("a message is sent from a TV without typing") {
            val messages = mutableListOf<String>()
            val model = PlayingDetailsModel(session = session, onSendMessage = { messages += it })
            ScreenFixture { PlayingDetailsScreen(model) }.use { screen ->
                screen.moveTo("Send message", Key.DirectionRight)
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Dinner is ready"
                screen.press(Key.DirectionCenter)
                screen.focused shouldBe "Send"
                messages.shouldBeEmpty()
                screen.press(Key.DirectionCenter)
            }
            messages shouldBe listOf("Dinner is ready")
        }

        test("the arrows of a remote control choose a value of a graph and leave it up and down") {
            val model = PlayingDetailsModel(session, bandwidth = PlayingGraph.ofBandwidth(graph))
            ScreenFixture { PlayingDetailsScreen(model) }.use { screen ->
                screen.moveTo("Bandwidth", Key.DirectionDown)
                screen.names shouldContain "8 Mbps"
                screen.press(Key.DirectionLeft)
                screen.names shouldContain "8 Mbps · Now"
                screen.press(Key.DirectionLeft)
                screen.names shouldContain "4 Mbps · 5 sec ago"
                screen.focused shouldBe "Bandwidth"
                screen.press(Key.DirectionDown)
                screen.focused shouldNotBe "Bandwidth"
                screen.names shouldNotContain "4 Mbps · 5 sec ago"
                screen.names.none { "table" in it } shouldBe true
            }
        }

        test("nothing moves when a stream is paused or goes on") {
            var model by mutableStateOf(PlayingDetailsModel(session.copy(position = 65.minutes, runtime = 142.minutes)))
            val content = @Composable { PlayingDetailsScreen(model) }

            fun check(
                width: Int,
                height: Int,
                isTelevision: Boolean = false,
            ) = ScreenFixture(
                width = width,
                height = height,
                isTelevision = isTelevision,
                hasTabs = false,
                screens = mapOf("screen" to content),
            ).use { screen ->
                val places = listOf(true, false, true).map { isPaused ->
                    model = model.copy(session = model.session?.copy(isPaused = isPaused))
                    screen.advance(500.milliseconds)
                    screen.names.any { it.startsWith("Ends at") } shouldBe !isPaused
                    listOf("Show", "Lea", if (isPaused) "Resume" else "Pause", "Stop", "Technical details").map { screen.boundsOf(it).top }
                }
                places.toSet() shouldHaveSize 1
            }
            check(360, 800)
            check(390, 844)
            check(1024, 768)
            check(960, 540, isTelevision = true)
        }

        test("a phone shows everything about a stream") {
            var limits = 0
            val messages = mutableListOf<String>()
            val model = PlayingDetailsModel(
                session = session,
                speed = PlayingGraph.ofSpeed(graph),
                onSendMessage = { messages += it },
                onChangeLimit = { limits++ },
            )
            val content = @Composable { PlayingDetailsScreen(model) }
            ScreenFixture(390, 844, isTelevision = false, hasTabs = false, screens = mapOf("screen" to content)).use { screen ->
                listOf(
                    "Paused · 10:00 of 40:00",
                    "Transcoding: Bandwidth limit",
                    "Slower than real time",
                ).forEach { screen.names shouldContain it }
                screen.click("Change the limit")
                limits shouldBe 1

                screen.click("Send message")
                screen.names shouldContain "Message to Lea"
                screen.click("Dinner is ready")
                messages.shouldBeEmpty()
                screen.click("Send")
                messages shouldBe listOf("Dinner is ready")
            }
        }

        test("a player without a connection can only be stopped, and the end stays on the screen") {
            var hasLeft = false
            var model by mutableStateOf(PlayingDetailsModel(session.copy(canControl = false), onBack = { hasLeft = true }))
            ScreenFixture { PlayingDetailsScreen(model) }.use { screen ->
                screen.focused shouldBe "Stop"
                screen.names shouldContain "This device can't be controlled from here."
                screen.names shouldNotContain "Send message"
                model = model.copy(hasEnded = true)
                screen.advance(500.milliseconds)
                screen.names shouldContain "This stream has ended\nShow for Lea"
                screen.click("Server overview")
                hasLeft shouldBe true
            }
        }
    })
