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
package anystream.screens

import androidx.compose.runtime.Composition
import androidx.compose.runtime.collectAsState
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.client.json
import anystream.components.LocalToaster
import anystream.components.Toaster
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.SubtitleTrack
import anystream.models.UserId
import anystream.models.UserListId
import anystream.models.VideoQuality
import anystream.models.api.CinemaProgram
import anystream.models.api.CinemaVideo
import anystream.models.api.Playlist
import anystream.models.api.PlaylistItem
import anystream.models.api.PlaylistResponse
import anystream.models.api.TvAiring
import anystream.models.api.TvChannel
import anystream.models.api.TvPlayback
import anystream.playFromPlaylist
import anystream.playTitle
import anystream.playerMediaLinkId
import anystream.playerPlaylist
import anystream.playerStartOver
import anystream.settle
import anystream.tuneChannel
import anystream.waitUntil
import io.ktor.websocket.Frame
import kotlinx.browser.document
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.TestResult
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.Element
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLMediaElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant

class PlayerScreenTest {
    private val root = document.createElement("div").also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val mediaPrototype = js("HTMLMediaElement.prototype")
    private val originalPlay = mediaPrototype.play
    private var plays = 0
    private var composition: Composition? = null

    private val state = PlaybackState(
        id = PlaybackStateId("token"),
        mediaLinkId = MediaLinkId("link"),
        metadataId = MetadataId("movie"),
        userId = UserId("user"),
        position = ZERO,
        runtime = 1.hours,
        createdAt = Instant.fromEpochSeconds(0),
        updatedAt = Instant.fromEpochSeconds(0),
    )
    private var source = PlaybackSource(
        url = "/video.mp4",
        mimeType = "video/mp4",
        method = PlaybackMethod.DIRECT,
        qualities = listOf(VideoQuality(720, 3_000_000)),
    )

    @BeforeTest
    fun prepareBrowser() {
        mediaPrototype.play = {
            plays += 1
            Promise.resolve(Unit)
        }
    }

    @AfterTest
    fun cleanUp() {
        composition?.dispose()
        js("delete document.fullscreenElement")
        mediaPrototype.play = originalPlay
        root.remove()
        playerStartOver.value = null
        playerMediaLinkId.value = null
        playerPlaylist.value = null
    }

    private fun buttons(text: String): List<HTMLElement> = root.all("button").filter { text in it.textContent.orEmpty() }

    private suspend fun click(text: String) {
        waitUntil { buttons(text).isNotEmpty() }
        buttons(text).first().click()
    }

    private suspend fun openOptions() {
        waitUntil { document.getElementById(PLAYER_MENU_BUTTON) != null }
        (document.getElementById(PLAYER_MENU_BUTTON) as HTMLElement).click()
    }

    private fun playlistIs(vararg titles: String) {
        val items = titles.map { PlaylistItem(MetadataId(it), it, mediaLinkId = MediaLinkId("file-$it")) }
        server.bodies["/api/playlists/list"] =
            json.encodeToString(PlaylistResponse(Playlist(UserListId("list"), "List", items.size), items))
    }

    private fun playFrom(playlistId: UserListId) {
        playFromPlaylist(MediaLinkId("file-A"), playlistId)
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) { playerMediaLinkId.collectAsState().value?.let { PlayerScreen(it) } }
        }
    }

    private fun connectPlayer() {
        server.onPlayback = {
            val reply = json.encodeToJsonElement(state).jsonObject + ("source" to json.encodeToJsonElement(source))
            incoming.send(Frame.Text(JsonObject(reply).toString()))
        }
    }

    @Test
    fun aPlaylistThatWasChangedGoesOnAsItIsNow() =
        runTest {
            connectPlayer()
            playlistIs("A", "B", "C")
            playFrom(UserListId("list"))
            waitUntil { plays > 0 && root.all("[aria-label*='title']").isNotEmpty() }
            settle()
            playlistIs("A", "C")
            reachEnd()
            waitUntil { root.all(".as-up-next-title").singleOrNull()?.textContent == "C" }
            assertEquals("C", root.all(".as-up-next-title").single().textContent)
        }

    private fun reachEnd() {
        val video = root.querySelector("video") as HTMLMediaElement
        js("Object").defineProperty(video, "ended", js("({ value: true })"))
        video.dispatchEvent(Event("pause"))
    }

    @Test
    fun thePlayerClosesAfterTheLastTitle() =
        runTest {
            connectPlayer()
            playlistIs("A", "B")
            playFrom(UserListId("list"))
            waitUntil { plays > 0 && root.all("[aria-label*='title']").isNotEmpty() }
            settle()
            playlistIs("A")
            reachEnd()
            waitUntil { playerMediaLinkId.value == null }
            assertEquals(null, playerMediaLinkId.value)
        }

    private fun programOf(
        file: String,
        age: Duration = ZERO,
    ) = TvPlayback(
        channel = TvChannel("channel", "Channel", logo = "CH", watermark = true),
        airing = TvAiring("channel:0:$file", "channel", start = 0, end = 0, title = file),
        now = server.client.liveTv.now() - age.inWholeMilliseconds,
        position = 0,
        file = MediaLinkId(file),
    )

    private fun playChannel(
        file: String,
        age: Duration = ZERO,
    ) {
        // There is no file, which would end the attempt.
        root.addEventListener("error", { it.stopImmediatePropagation() }, true)
        tuneChannel(server.client.together, programOf(file, age))
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) { playerMediaLinkId.collectAsState().value?.let { PlayerScreen(it) } }
        }
    }

    @Test
    fun aSmallChannelStaysSmallWhenTheNextProgramStarts() =
        runTest {
            connectPlayer()
            playChannel("first")
            waitUntil { plays > 0 }
            assertEquals("CH", root.all(".as-player-logo").single().textContent)
            root.all("[aria-label='Small player']").first().click()
            waitUntil { root.all(".as-player-mini").isNotEmpty() }
            val outside = document.createElement("button") as HTMLElement
            document.body!!.appendChild(outside)
            outside.focus()
            server.results["/api/live-tv/tune"] = json.encodeToString(programOf("second"))
            reachEnd()
            waitUntil { playerMediaLinkId.value == MediaLinkId("second") && plays > 1 }
            val focused = document.activeElement
            outside.remove()
            assertEquals(MediaLinkId("second"), playerMediaLinkId.value)
            assertEquals(1, root.all(".as-player-mini").size)
            assertEquals<Element?>(outside, focused)
        }

    @Test
    fun aProgramStartsOverEveryTime() =
        runTest {
            connectPlayer()
            playChannel("first")
            waitUntil { plays > 0 }
            repeat(2) {
                val before = playerStartOver.value
                click("Start over")
                waitUntil { playerStartOver.value !== before }
                settle()
                assertEquals(ZERO, playerStartOver.value?.position)
                assertTrue(playerStartOver.value !== before)
            }
        }

    @Test
    fun aChannelThatStartsTooLateGoesOnWithWhatIsLive() =
        runTest {
            connectPlayer()
            server.results["/api/live-tv/tune"] = json.encodeToString(programOf("live"))
            playChannel("old", age = 1.hours)
            waitUntil { playerMediaLinkId.value == MediaLinkId("live") }
            assertEquals(MediaLinkId("live"), playerMediaLinkId.value)
        }

    @Test
    fun theFileOfAChannelCanBePlayedAsATitle() =
        runTest {
            connectPlayer()
            playChannel("first")
            waitUntil { root.all(".as-player-logo").isNotEmpty() }
            playTitle(MediaLinkId("first"))
            waitUntil { root.all(".as-player-logo").isEmpty() }
            assertTrue(root.all(".as-player-logo").isEmpty())
            assertEquals(null, playerStartOver.value)
            assertEquals(1, root.all(".as-player").size)
        }

    @Test
    fun messagesAreInsideOfThePlayerInFullscreen() =
        runTest {
            lateinit var toaster: Toaster
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) {
                    toaster = LocalToaster.current
                    PlayerScreen(MediaLinkId("link"))
                }
            }
            toaster.show("Starts soon")
            waitUntil { root.all(".as-toast").isNotEmpty() }
            assertTrue(root.all(".as-player .as-toast").isEmpty())
            js("Object").defineProperty(document, "fullscreenElement", js("({ value: document.body, configurable: true })"))
            document.dispatchEvent(Event("fullscreenchange"))
            waitUntil { root.all(".as-player .as-toast").isNotEmpty() }
            assertEquals(1, root.all(".as-player .as-toast").size)
            assertEquals(1, root.all(".as-toast").size)
            js("delete document.fullscreenElement")
            document.dispatchEvent(Event("fullscreenchange"))
            waitUntil { root.all(".as-toast").isNotEmpty() && root.all(".as-player .as-toast").isEmpty() }
            assertTrue(root.all(".as-player .as-toast").isEmpty())
            assertEquals(1, root.all(".as-toast").size)
        }

    @Test
    fun aPlaylistIsForgottenWhenSomethingElseIsPlayed() =
        runTest {
            playFrom(UserListId("list"))
            settle()
            assertEquals(UserListId("list"), playerPlaylist.value?.playlistId)
            playerMediaLinkId.value = MediaLinkId("file-Y")
            waitUntil { playerPlaylist.value == null }
            assertEquals(null, playerPlaylist.value)
        }

    @Test
    fun theMovieStartsAfterItsTrailersWereSkipped() =
        runTest {
            connectPlayer()
            val trailers = listOf("One", "Two", "Three").map { CinemaVideo(MediaLinkId("trailer-$it"), it) }
            server.bodies["/api/cinema/program/link"] = json.encodeToString(CinemaProgram(trailers))
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { PlayerScreen(MediaLinkId("link")) }
            }
            // There is no file, which would end the trailers.
            root.addEventListener("error", { it.stopImmediatePropagation() }, true)

            fun title() = root.all(".as-player-title").singleOrNull()?.textContent

            waitUntil { title() == "One" && plays == 1 }
            click("Skip")
            waitUntil { title() == "Two" && plays == 2 }
            assertEquals("Two", title())
            assertTrue(root.all("#player").isEmpty())
            click("Skip all")
            waitUntil { root.all("#player").isNotEmpty() && plays == 3 }
            assertEquals(3, plays)
            assertTrue(buttons("Skip").isEmpty())
        }

    @Test
    fun thePicturesForSeekingWaitForTheVideo() =
        runTest {
            source = source.copy(previewsUrl = "/api/image/previews/link")
            connectPlayer()
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { PlayerScreen(MediaLinkId("link")) }
            }
            // There is no file, which would end the attempt.
            root.addEventListener("error", { it.stopImmediatePropagation() }, true)
            waitUntil { plays > 0 }
            settle()
            val request = "GET /api/image/previews/link"
            assertTrue(request !in server.requests)
            root.querySelector("video")!!.dispatchEvent(Event("canplay"))
            waitUntil { request in server.requests }
            assertTrue(request in server.requests)
        }

    @Test
    fun theSmallPlayerSkipsLikeTheLargeOne() =
        runTest {
            connectPlayer()
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { PlayerScreen(MediaLinkId("link")) }
            }
            // There is no file, which would end the attempt.
            root.addEventListener("error", { it.stopImmediatePropagation() }, true)

            fun skips() = root.all(".as-player-buttons [aria-label$='seconds']").map { it.getAttribute("aria-label") }

            waitUntil { skips().isNotEmpty() }
            val large = skips()
            assertEquals(listOf<String?>("Back 10 seconds", "Forward 10 seconds"), large)
            root.all("[aria-label='Small player']").first().click()
            waitUntil { root.all(".as-player-mini").isNotEmpty() }
            assertEquals(large, skips())
        }

    @Test
    fun keysMoveTheSubtitlesOfThisFile() =
        runTest {
            source = source.copy(subtitleTracks = listOf(SubtitleTrack("text", "subrip")), subtitleTrack = "text")
            connectPlayer()
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { PlayerScreen(MediaLinkId("link")) }
            }
            waitUntil { plays > 0 }
            listOf("h", "h", "h", "g").forEach {
                document.body!!.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = it, bubbles = true)))
            }
            waitUntil { root.all(".as-player-hint").single().textContent != "" }
            assertEquals("Subtitles: 0.2 s later", root.all(".as-player-hint").single().textContent)
            val delays = server.client.playbackPreferences.subtitles.delays
            assertEquals(200.milliseconds, delays[MediaLinkId("link")])
            assertEquals(ZERO, delays[MediaLinkId("other")])
        }

    @Test
    fun aKeyShowsAndHidesTheShortcuts() =
        runTest {
            composition = renderComposable(root) {
                FakeApp(server.client, FakeRouter()) { PlayerScreen(MediaLinkId("link")) }
            }
            settle()

            fun press(target: Element) = target.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "?", bubbles = true)))
            press(document.body!!)
            waitUntil { root.all(".as-player-keys").isNotEmpty() }
            press(root.all(".as-player-keys").single())
            waitUntil { root.all(".as-player-keys").isEmpty() }
            assertTrue(root.all(".as-player-keys").isEmpty())
        }

    /** The sleep timer pauses the video, then the server can't be reached for a moment. */
    private fun checkPlaysAfter(action: suspend () -> Unit): TestResult =
        runTest {
            val failure = CompletableDeferred<Unit>()
            server.onPlayback = {
                val reply = json.encodeToJsonElement(state).jsonObject + ("source" to json.encodeToJsonElement(source))
                incoming.send(Frame.Text(JsonObject(reply).toString()))
                if (failure.isActive) {
                    failure.await()
                    incoming.close()
                }
            }
            // Otherwise the player closes at the end.
            playlistIs("A", "B")
            playFrom(UserListId("list"))
            waitUntil { plays > 0 && root.all("[aria-label*='title']").isNotEmpty() }
            openOptions()
            click("Sleep timer")
            click("End of video")
            reachEnd()
            // The timer is off again.
            waitUntil { root.all("[aria-label='Sleep timer'] [aria-checked=true]").singleOrNull()?.textContent == "Off" }
            openOptions()
            failure.complete(Unit)
            waitUntil { buttons("Try again").isNotEmpty() }

            plays = 0
            action()
            settle(500)
            assertEquals(1, plays)
        }

    @Test
    fun playsAgainAfterTheSleepTimerAndAnError() = checkPlaysAfter { click("Try again") }

    @Test
    fun playsWithAnotherQualityAfterTheSleepTimerAndAnError() =
        checkPlaysAfter {
            click(PLAYER_MENU)
            click("Quality")
            click("720p")
        }
}
