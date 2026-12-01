/*
 * AnyStream
 * Copyright (C) 2024 AnyStream Maintainers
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
package anystream.music

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import anystream.FakeApp
import anystream.FakeRouter
import anystream.FakeServer
import anystream.all
import anystream.answerLikeSafari
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.UserId
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicAlbumsResponse
import anystream.models.api.MusicTrack
import anystream.playerMediaLinkId
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.music.RepeatMode
import anystream.screens.AlbumScreen
import anystream.screens.MusicLibraryScreen
import anystream.waitUntil
import io.ktor.websocket.Frame
import kotlinx.browser.document
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLMediaElement
import org.w3c.dom.events.Event
import kotlin.js.Promise
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class MusicPlayerTest {
    private val root = (document.createElement("div") as HTMLElement).also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val mediaPrototype = js("HTMLMediaElement.prototype")
    private val originalPlay = mediaPrototype.play
    private var plays = 0
    private var composition: Composition? = null
    private val player = MusicPlayer(server.client)

    private val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist", 2001)
    private val tracks = listOf("a", "b", "c").map {
        MusicTrack(
            id = MetadataId(it),
            title = "Song $it",
            artist = "Artist",
            albumId = album.id,
            album = album.title,
            duration = 3.minutes,
            mediaLinkId = MediaLinkId("link-$it"),
        )
    }
    private val audio get() = document.querySelector("audio") as HTMLMediaElement

    @BeforeTest
    fun prepareBrowser() {
        answerLikeSafari()
        mediaPrototype.play = {
            plays += 1
            Promise.resolve(Unit)
        }
        server.onPlayback = {
            val state = PlaybackState(
                id = PlaybackStateId("token"),
                mediaLinkId = MediaLinkId("link"),
                metadataId = MetadataId("a"),
                userId = UserId("user"),
                position = ZERO,
                runtime = 3.minutes,
                createdAt = Instant.fromEpochSeconds(0),
                updatedAt = Instant.fromEpochSeconds(0),
            )
            val source = PlaybackSource(url = "/song.mp3", mimeType = "audio/mpeg", method = PlaybackMethod.DIRECT)
            val reply = json.encodeToJsonElement(state).jsonObject + ("source" to json.encodeToJsonElement(source))
            incoming.send(Frame.Text(JsonObject(reply).toString()))
        }
    }

    @AfterTest
    fun cleanUp() {
        player.stop()
        composition?.dispose()
        mediaPrototype.play = originalPlay
        root.remove()
        playerMediaLinkId.value = null
    }

    private fun show(content: @Composable () -> Unit) {
        composition = renderComposable(root) {
            FakeApp(server.client, FakeRouter()) {
                CompositionLocalProvider(LocalMusicPlayer provides player) {
                    content()
                    MusicBar(player)
                }
            }
        }
    }

    private suspend fun awaitPlay(count: Int) {
        waitUntil { plays >= count }
        assertEquals(count, plays)
        audio.dispatchEvent(Event("loadedmetadata"))
    }

    private fun button(label: String) = root.all("button").single { it.getAttribute("aria-label") == label }

    @Test
    fun anAlbumPlaysToItsEndWithoutTheScreen() =
        runTest {
            player.play(tracks, startIndex = 1)
            awaitPlay(1)
            assertEquals("Song b · Artist · AnyStream", document.title)
            audio.dispatchEvent(Event("ended"))
            assertEquals("Song c", player.queue?.current?.title)
            awaitPlay(2)
            audio.dispatchEvent(Event("ended"))
            assertFalse(player.isPlaying)
            assertEquals("Song c", player.queue?.current?.title)
        }

    @Test
    fun aRepeatedTrackPlaysAgain() =
        runTest {
            player.play(tracks)
            player.setRepeat(RepeatMode.ONE)
            awaitPlay(1)
            audio.dispatchEvent(Event("ended"))
            waitUntil { plays == 2 }
            assertEquals(2, plays)
            assertEquals("Song a", player.queue?.current?.title)
            assertTrue(player.isPlaying)
        }

    @Test
    fun aVideoPausesTheMusic() =
        runTest {
            show {}
            player.play(tracks)
            awaitPlay(1)
            playerMediaLinkId.value = MediaLinkId("video")
            waitUntil { !player.isPlaying }
            assertNull(document.querySelector("audio"))
            assertEquals("Song a", player.queue?.current?.title)
            waitUntil { root.all(".as-music-bar").isEmpty() }
            assertTrue(root.all(".as-music-bar").isEmpty())

            player.togglePlaying()
            assertNull(playerMediaLinkId.value)
            awaitPlay(2)
        }

    @Test
    fun anAlbumIsPlayedFromTheChosenTrack() =
        runTest {
            show { AlbumScreen(AlbumScreenModel(MusicState.Loaded(MusicAlbumResponse(album, tracks)))) }
            waitUntil { root.all(".as-music-row").size == 3 }
            button("Play Song c").click()
            waitUntil { root.all(".as-music-bar").isNotEmpty() }
            assertEquals("Song c", player.queue?.current?.title)
            assertTrue(button("Next track").hasAttribute("disabled"))
            button("Repeat").click()
            waitUntil { !button("Next track").hasAttribute("disabled") }
            button("Next track").click()
            assertEquals("Song a", player.queue?.current?.title)
            button("Stop the music").click()
            waitUntil { root.all(".as-music-bar").isEmpty() }
            assertNull(player.queue)
        }

    @Test
    fun aLibraryListsItsAlbums() =
        runTest {
            val library = Library(LibraryId("music"), MediaKind.MUSIC, "Music")
            server.bodies["/api/music/library/music/albums"] = json.encodeToString(MusicAlbumsResponse(listOf(album), 1))
            show { MusicLibraryScreen(library) }
            waitUntil { root.querySelector("a[href*='/album/album']") != null }
            assertTrue(root.querySelector("a[href*='/album/album']") != null)
            assertEquals("1 album", root.querySelector(".as-library-count")?.textContent)
            assertTrue(root.all("button").none { "Watched" in it.textContent.orEmpty() })
        }
}
