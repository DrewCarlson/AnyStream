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
import anystream.waitUntil
import kotlinx.browser.document
import kotlinx.browser.window
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLButtonElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val PATH = "/api/admin/playback-sessions"

class NowPlayingTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val confirm = window.asDynamic().confirm
    private var composition: Composition? = null
    private val lea = UserPublic(UserId("lea"), "lea", "Lea")

    @AfterTest
    fun cleanUp() {
        window.asDynamic().confirm = confirm
        composition?.dispose()
        root.remove()
    }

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
        reasons = setOf(PlaybackReason.AUDIO_CODEC),
        isPaused = true,
        device = "Chrome on macOS",
        client = "Web",
        audioTitle = AudioTitle("Song", "Artist", MetadataId("album")),
        source = StreamDetails(container = "flac", audioCodec = "flac", audioChannels = 2, bitrate = 900_000),
        output = StreamDetails(container = "hls", audioCodec = "aac", audioChannels = 2, bitrate = 192_000),
        previewsUrl = "/api/image/previews/link",
    )

    private fun check(
        playing: PlaybackSessions,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[PATH] = json.encodeToString(playing)
            composition = renderComposable(root) { FakeApp(server.client, FakeRouter()) { NowPlaying() } }
            waitUntil { root.all("li").size == playing.sessions.size && "Loading" !in root.innerHTML }
            block()
        }

    @Test
    fun aCardTellsWhatIsPlayedAndHow() =
        check(PlaybackSessions(listOf(session), mapOf(lea.id to lea))) {
            val text = root.textContent.orEmpty()
            listOf(
                "Song",
                "Artist",
                "Lea · Chrome on macOS · Web",
                "Paused · 1:05 of 4:00",
                "2 min left",
                "Transcoding",
                "The player doesn't support this audio codec",
                "FLAC Stereo → AAC Stereo",
                "900 kbps → up to 192 kbps",
            ).forEach { assertContains(text, it) }
            val images = root.all("img").map { it.getAttribute("src").orEmpty() }
            assertContains(images, "https://test.invalid/api/image/previews/link/60000.jpg")
        }

    @Test
    fun aStreamIsStoppedAfterAQuestion() =
        check(PlaybackSessions(listOf(session), mapOf(lea.id to lea))) {
            var question = ""
            window.asDynamic().confirm = { text: String ->
                question = text
                true
            }
            server.bodies[PATH] = json.encodeToString(PlaybackSessions())
            (root.all("button[aria-label='Stop Song for Lea']").single() as HTMLButtonElement).click()
            waitUntil { "Nothing is playing" in root.textContent.orEmpty() }
            assertEquals("Stop Song for Lea? They can start it again.", question)
            assertContains(server.requests, "DELETE /api/stream/stop/session")
            assertContains(root.textContent.orEmpty(), "Nothing is playing")
        }

    @Test
    fun itTellsWhenNothingIsPlaying() =
        check(PlaybackSessions()) {
            waitUntil { "Nothing is playing" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Nothing is playing")
        }
}
