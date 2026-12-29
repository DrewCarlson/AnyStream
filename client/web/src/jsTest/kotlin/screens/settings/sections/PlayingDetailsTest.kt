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
package anystream.screens.settings.sections

import androidx.compose.runtime.Composition
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.models.AudioTitle
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackReason
import anystream.models.PlaybackSession
import anystream.models.PlaybackSessionId
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.StreamDetails
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.PlaybackSessions
import anystream.models.api.SessionCommand
import anystream.models.api.SessionGraph
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.EventInit
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val SESSIONS = "/api/admin/playback-sessions"
private const val COMMAND = "$SESSIONS/session/command"

class PlayingDetailsTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null
    private val lea = UserPublic(UserId("lea"), "lea", "Lea")
    private val session = PlaybackSession(
        id = PlaybackSessionId("session"),
        state = PlaybackState(
            id = PlaybackStateId("state"),
            mediaLinkId = MediaLinkId("link"),
            metadataId = MetadataId("track"),
            userId = lea.id,
            position = 65.seconds,
            runtime = 4.minutes,
            createdAt = Instant.fromEpochSeconds(0),
            updatedAt = Instant.fromEpochSeconds(0),
        ),
        method = PlaybackMethod.HLS_FULL,
        reasons = setOf(PlaybackReason.BANDWIDTH_LIMIT),
        isPaused = true,
        device = "Chrome on macOS",
        client = "Web",
        audioTitle = AudioTitle("Song", "Artist", MetadataId("album")),
        source = StreamDetails(container = "flac", audioCodec = "flac", audioChannels = 2, bitrate = 900_000),
        output = StreamDetails(container = "hls", audioCodec = "aac", audioChannels = 2, bitrate = 192_000),
        isRemote = true,
        canControl = true,
    )

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        root.remove()
    }

    private fun plays(vararg sessions: PlaybackSession) = json.encodeToString(PlaybackSessions(sessions.toList(), mapOf(lea.id to lea)))

    private fun check(
        played: PlaybackSession = session,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[SESSIONS] = plays(played)
            server.bodies["$SESSIONS/session/graph"] =
                json.encodeToString(SessionGraph(5.seconds, listOf(4_000_000, 8_000_000), listOf(2.5f, .8f)))
            composition = renderComposable(root) { FakeApp(server.client, router) { PlayingDetails(session.id) } }
            waitUntil { root.all(".as-playing-plot").size == 2 }
            block()
        }

    private fun text() = root.textContent.orEmpty()

    private fun button(label: String) =
        document.body!!.all("button").first { (it.getAttribute("aria-label") ?: it.textContent?.trim()) == label }

    private fun input() = document.body!!.all("dialog input").single() as HTMLInputElement

    private fun type(text: String) {
        input().value = text
        input().dispatchEvent(Event("input", EventInit(bubbles = true)))
    }

    private fun submit(label: String) =
        document.body!!
            .all("dialog button")
            .single { it.textContent == label }
            .click()

    @Test
    fun itTellsEverythingAboutAStream() =
        check {
            listOf(
                "Paused · 1:05 of 4:00",
                "Transcoding: Bandwidth limit",
                "The original needs 0.9 Mbps, up to 0.2 Mbps is sent.",
                "FLAC Stereo",
                "Up to 0.2 Mbps",
                "Outside the home network",
                "Slower than real time",
            ).forEach { assertContains(text(), it) }
            button("Change the limit").click()
            assertEquals(listOf("/settings/network#streaming.remote_max_mbps"), router.opened)
        }

    @Test
    fun aStreamIsResumedAndGetsAMessage() =
        check {
            button("Resume").click()
            waitUntil { server.changes.size == 1 }
            waitUntil { "Pause" in root.all(".as-playing-actions button").map { it.textContent } }
            button("Send message").click()
            waitUntil { document.body!!.all("dialog input").isNotEmpty() }
            button("Dinner is ready").click()
            waitUntil { input().value.isNotEmpty() }
            submit("Send")
            waitUntil { server.changes.size == 2 }
            assertEquals(
                listOf(SessionCommand.Resume, SessionCommand.Message("Dinner is ready")),
                server.changes.map { json.decodeFromString<SessionCommand>(it) },
            )
            assertEquals(2, server.requests.count { it == "POST $COMMAND" })
        }

    @Test
    fun theEndKeepsItsPlaceWhilePaused() =
        check {
            fun end() = root.all(".as-playing-times span").single { it.textContent.orEmpty().startsWith("Ends at") }
            assertTrue(end().classList.contains("invisible"))
            button("Resume").click()
            waitUntil { !end().classList.contains("invisible") }
        }

    @Test
    fun aStoppedStreamStaysOnThePage() =
        check {
            button("Stop").click()
            waitUntil { document.body!!.all("dialog input").isNotEmpty() }
            assertContains(document.body!!.textContent.orEmpty(), "Playback stops for Lea. They can start it again.")
            type("Good night")
            server.bodies[SESSIONS] = plays()
            submit("Stop")
            waitUntil { "This stream has ended" in text() }
            assertContains(server.requests, "DELETE /api/stream/stop/session")
            assertContains(text(), "Song for Lea")
            assertTrue(root.all("button").isEmpty())
            root.all(".as-back-link").single().click()
            assertEquals(listOf("/settings/overview"), router.opened)
        }

    @Test
    fun otherPlayersCanOnlyBeStopped() =
        check(session.copy(canControl = false)) {
            assertContains(text(), "This device can't be controlled from here.")
            assertEquals(listOf("Stop"), root.all(".as-playing-actions button").map { it.textContent?.trim() })
        }

    @Test
    fun aGraphIsReadWithTheKeyboard() =
        check {
            val graph = root.all("[role=slider][aria-label=Bandwidth]").single()

            fun press(key: String) = graph.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = key, bubbles = true)))

            fun value(element: HTMLElement = graph) = element.getAttribute("aria-valuetext").orEmpty()
            assertContains(value(), "between 4 Mbps and 8 Mbps")
            press("ArrowLeft")
            waitUntil { value() == "8 Mbps, Now" }
            press("ArrowLeft")
            waitUntil { value() == "4 Mbps, 5 sec ago" }
            assertEquals("4 Mbps, 5 sec ago", value())
            assertContains(
                root
                    .all(".as-playing-tooltip")
                    .single()
                    .textContent
                    .orEmpty(),
                "4 Mbps",
            )
            assertFalse(root.all("button").any { "table" in it.textContent.orEmpty() })
        }
}
