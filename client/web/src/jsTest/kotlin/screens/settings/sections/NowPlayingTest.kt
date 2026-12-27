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
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLImageElement
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private const val PATH = "/api/admin/playback-sessions"

class NowPlayingTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val router = FakeRouter()
    private var composition: Composition? = null
    private val lea = UserPublic(UserId("lea"), "lea", "Lea")
    private val tom = UserPublic(UserId("tom"), "tom", "Tom")

    @AfterTest
    fun cleanUp() {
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
        bandwidth = 192_000,
    )

    private fun check(
        playing: PlaybackSessions,
        cards: Int = playing.sessions.size,
        block: suspend () -> Unit,
    ): TestResult =
        runTest {
            server.bodies[PATH] = json.encodeToString(playing)
            composition = renderComposable(root) { FakeApp(server.client, router) { NowPlaying() } }
            waitUntil { root.all("li").size == cards && "Loading" !in root.innerHTML }
            block()
        }

    private val users = mapOf(lea.id to lea, tom.id to tom)

    private fun cards() = root.all("a.as-playing-card")

    @Test
    fun aCardTellsWhatIsPlayedAndLeadsToMore(): TestResult {
        // The pictures don't exist here, and are replaced as soon as they fail.
        val failed = mutableListOf<String?>()
        root.addEventListener("error", { event -> failed += (event.target as? HTMLImageElement)?.getAttribute("src") }, true)
        return check(PlaybackSessions(listOf(session), users)) {
            val text = root.textContent.orEmpty()
            listOf(
                "1 stream · 1 transcoding · 0.2 Mbps",
                "Song",
                "Artist",
                "Lea · Chrome on macOS",
                "Transcoding · Audio",
                "Paused",
            ).forEach { assertContains(text, it) }
            waitUntil { failed.isNotEmpty() }
            assertContains(failed.first().orEmpty(), "/api/image/album/poster.jpg")
            val card = cards().single()
            assertEquals(
                "Song. Lea on Chrome on macOS. Paused. Transcoding, audio. 2 minutes left",
                card.getAttribute("aria-label"),
            )
            card.click()
            assertEquals(listOf("/settings/dashboard/playing/session"), router.opened)
        }
    }

    @Test
    fun theTimeGoesOnByItself() =
        check(PlaybackSessions(listOf(session.copy(isPaused = false)), users)) {
            fun left() = root.all(".as-playing-time").single().textContent
            val first = left()
            waitUntil { left() != first }
            assertNotEquals(first, left())
            assertTrue(left().orEmpty().startsWith("−2:5"))
        }

    @Test
    fun whoWatchesTogetherSharesACard(): TestResult {
        val group = listOf(lea.id, tom.id)
        val first = session.copy(group = group, startedAt = Instant.fromEpochSeconds(1))
        val second = session.copy(
            id = PlaybackSessionId("second"),
            state = session.state.copy(userId = tom.id),
            group = group,
            startedAt = Instant.fromEpochSeconds(2),
        )
        return check(PlaybackSessions(listOf(first, second), users), cards = 1) {
            assertContains(root.textContent.orEmpty(), "Lea with Tom · Chrome on macOS")
            assertContains(root.textContent.orEmpty(), "2 streams")
        }
    }

    @Test
    fun onlyTheFirstCardsAreShown(): TestResult {
        val sessions = (1..8).map { session.copy(id = PlaybackSessionId("$it")) }
        return check(PlaybackSessions(sessions, users), cards = 6) {
            root.all("button").single { it.textContent == "Show all 8" }.click()
            waitUntil { cards().size == 8 }
            assertEquals(8, cards().size)
            root.all("button").single { it.textContent == "Show fewer" }.click()
            waitUntil { cards().size == 6 }
            assertEquals(6, cards().size)
        }
    }

    @Test
    fun itTellsWhenNothingIsPlaying() =
        check(PlaybackSessions()) {
            waitUntil { "Nothing is playing" in root.textContent.orEmpty() }
            assertContains(root.textContent.orEmpty(), "Nothing is playing")
        }
}
