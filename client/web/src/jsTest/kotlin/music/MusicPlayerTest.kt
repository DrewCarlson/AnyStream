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
import anystream.client.json
import anystream.models.Library
import anystream.models.LibraryId
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.models.MediaKind
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.MusicPreferences
import anystream.models.PlaybackMethod
import anystream.models.PlaybackSource
import anystream.models.PlaybackState
import anystream.models.PlaybackStateId
import anystream.models.TrackLoudness
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookProgress
import anystream.models.api.AudiobookResponse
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
import anystream.screens.StoredVolume
import anystream.settle
import anystream.waitUntil
import io.ktor.websocket.Frame
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.jsonObject
import org.jetbrains.compose.web.renderComposable
import org.w3c.dom.HTMLElement
import org.w3c.dom.HTMLInputElement
import org.w3c.dom.HTMLMediaElement
import org.w3c.dom.events.Event
import org.w3c.dom.events.KeyboardEvent
import org.w3c.dom.events.KeyboardEventInit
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
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class MusicPlayerTest {
    private val root = (document.createElement("div") as HTMLElement).also { document.body!!.appendChild(it) }
    private val server = FakeServer()
    private val mediaPrototype = js("HTMLMediaElement.prototype")
    private val originalPlay = mediaPrototype.play
    private val originalSource = js("Object").getOwnPropertyDescriptor(mediaPrototype, "src")
    private var plays = 0

    /** The browser refuses all of them from this one on. */
    private var refusedPlay = Int.MAX_VALUE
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
    private val book = AudiobookResponse(
        book = Audiobook(
            id = MetadataId("book"),
            title = "Book",
            duration = 120.minutes,
            addedAt = Instant.fromEpochSeconds(0),
            progress = AudiobookProgress(70.minutes, Instant.fromEpochSeconds(0)),
        ),
        parts = listOf(
            AudiobookPart(MediaLinkId("one"), ZERO, 60.minutes),
            AudiobookPart(MediaLinkId("two"), 60.minutes, 60.minutes),
        ),
        chapters = listOf(
            AudiobookChapter("First", ZERO, 60.minutes),
            AudiobookChapter("Second", 60.minutes, 60.minutes),
        ),
    )
    private val audio get() = document.querySelector("audio") as HTMLMediaElement

    @BeforeTest
    fun prepareBrowser() {
        mediaPrototype.play = {
            plays += 1
            if (plays >= refusedPlay) Promise.reject(Throwable("NotAllowedError")) else Promise.resolve(Unit)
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
        js("Object").defineProperty(mediaPrototype, "src", originalSource)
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

    private val decks get() = document.body!!.all("audio").map { it as HTMLMediaElement }

    /** Only pretends to load, so that a second player doesn't fail because of the missing file. */
    private fun ignoreSources() {
        val ignored = js(
            """({
                configurable: true,
                get: function() { return ''; },
                set: function() {
                    var element = this;
                    setTimeout(function() { element.dispatchEvent(new Event('loadstart')); });
                }
            })""",
        )
        js("Object").defineProperty(mediaPrototype, "src", ignored)
    }

    private fun HTMLMediaElement.playTo(seconds: Double) {
        js("Object").defineProperty(this, "currentTime", js("({ value: seconds, writable: true, configurable: true })"))
        dispatchEvent(Event("timeupdate"))
    }

    /** Plays the first track until the second one is ready on another player. */
    private suspend fun prepareSecondTrack() {
        ignoreSources()
        player.play(tracks)
        awaitPlay(1)
        audio.playTo(100.0)
        assertEquals(1, decks.size)
        audio.playTo(155.0)
        waitUntil { decks.size == 2 && decks[1].oncanplay != null }
        assertEquals(2, decks.size)
        decks[1].dispatchEvent(Event("canplay"))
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
    fun theNextTrackStartsOnASecondPlayerRightAtTheEnd() =
        runTest {
            prepareSecondTrack()
            assertEquals("Song a", player.queue?.current?.title)
            assertEquals(1, plays)
            audio.playTo(179.99)
            waitUntil { player.queue?.current?.title == "Song b" }
            assertEquals("Song b", player.queue?.current?.title)
            assertEquals(2, plays)
            assertTrue(player.isPlaying)
            // The end of the first player changes nothing any more.
            decks[0].dispatchEvent(Event("ended"))
            assertEquals("Song b", player.queue?.current?.title)
        }

    @Test
    fun aShortTrackIsFadedInCompletely() =
        runTest {
            localStorage.clear()
            server.bodies["/api/music/preferences"] = json.encodeToString(MusicPreferences(crossfade = 12.seconds))
            ignoreSources()
            player.play(tracks.map { it.copy(albumId = MetadataId("album-${it.id.value}"), duration = 36.seconds) })
            awaitPlay(1)
            waitUntil { server.client.music.preferences.value.crossfade == 12.seconds }
            audio.playTo(1.0)
            waitUntil { decks.size == 2 && decks[1].oncanplay != null }
            decks[1].dispatchEvent(Event("canplay"))
            audio.playTo(24.0)
            waitUntil { player.queue?.current?.title == "Song b" }
            // The one after it could be loaded already.
            decks[1].playTo(0.5)
            settle()
            assertTrue(decks[1].volume < 0.9)
            assertTrue(decks[0].volume > 0.1)
        }

    @Test
    fun theNextTrackIsLoadedWhenTheBrowserRefusesASecondPlayer() =
        runTest {
            refusedPlay = 2
            prepareSecondTrack()
            audio.playTo(179.99)
            waitUntil { plays == 2 }
            settle()
            assertEquals("Song a", player.queue?.current?.title)
            refusedPlay = Int.MAX_VALUE
            audio.dispatchEvent(Event("ended"))
            assertEquals("Song b", player.queue?.current?.title)
            awaitPlay(3)
        }

    @Test
    fun loudTracksArePlayedQuieter() =
        runTest {
            // The volume that other tests have chosen.
            localStorage.clear()
            player.play(listOf(tracks[0].copy(loudness = TrackLoudness(trackGain = -20.0))))
            awaitPlay(1)
            assertEquals(0.1, audio.volume, absoluteTolerance = 0.001)
        }

    @Test
    fun lyricsFollowTheMusicAndJumpToALine() =
        runTest {
            val lyrics = Lyrics(listOf(LyricsLine("One", 10.seconds), LyricsLine("Two", 20.seconds)))
            server.bodies["/api/music/tracks/link-a/lyrics"] = json.encodeToString(lyrics)
            server.bodies["/api/music/tracks/link-b/lyrics"] = json.encodeToString(Lyrics(listOf(LyricsLine("Three"))))
            show {}
            player.play(tracks)
            awaitPlay(1)
            waitUntil { root.all(".as-music-bar").isNotEmpty() }
            button("Lyrics").click()
            waitUntil { root.all(".as-music-line").size == 2 }
            assertTrue(root.all("[aria-current]").isEmpty())
            root.all(".as-music-line")[1].click()
            assertEquals(20.seconds, player.shownPosition)
            waitUntil { root.all("[aria-current]").isNotEmpty() }
            assertEquals("Two", root.all("[aria-current]").single().textContent)

            player.next()
            waitUntil { "Three" in root.querySelector(".as-music-lyrics")?.textContent.orEmpty() }
            assertEquals("Three", root.querySelector(".as-music-lyrics")?.textContent)
            assertTrue(root.all(".as-music-line").isEmpty())
        }

    @Test
    fun expandedLyricsFollowTheAudioClockBetweenBrowserEvents() =
        runTest {
            ignoreSources()
            val lyrics = Lyrics(List(60) { LyricsLine("Line $it", (it + 1).seconds) })
            server.bodies["/api/music/tracks/link-a/lyrics"] = json.encodeToString(lyrics)
            show {}
            player.play(tracks)
            awaitPlay(1)
            js("Object").defineProperty(audio, "readyState", js("({ value: 4, configurable: true })"))
            audio.playTo(1.0)
            audio.dispatchEvent(Event("playing"))
            waitUntil { root.all(".as-music-bar").isNotEmpty() }
            button("Expand player").click()
            waitUntil { root.all(".as-stage").isNotEmpty() }
            root.all(".as-stage [aria-label='Lyrics']").single().click()

            fun current() = root.querySelector(".as-music-line[aria-current]")?.textContent
            waitUntil { current() == "Line 0" }
            assertEquals("Line 0", current())

            // No timeupdate event. Only the media clock moves.
            audio.currentTime = 45.0
            waitUntil { current() == "Line 44" }
            assertEquals("Line 44", current())
            assertEquals(1.seconds, player.shownPosition)
            audio.playTo(0.0)
            waitUntil { current() == null }
            assertNull(current())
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
    fun theTrackBeforeIsNotHeardWhileTheNextOneLoads() =
        runTest {
            player.play(tracks)
            awaitPlay(1)
            js("Object").defineProperty(audio, "ended", js("({ value: true, configurable: true })"))
            player.next()
            player.togglePlaying()
            assertEquals("Song b", player.queue?.current?.title)
            assertFalse(player.isPlaying)
            player.togglePlaying()
            assertTrue(player.isPlaying)
            assertEquals(1, plays)
            awaitPlay(2)
        }

    @Test
    fun aBookThatIsStillLoadingDoesNotCloseAVideo() =
        runTest {
            server.bodies["/api/audiobooks/book"] = json.encodeToString(book)
            player.continueBook(MetadataId("book"), onFailure = {})
            playerMediaLinkId.value = MediaLinkId("video")
            settle()
            assertEquals(MediaLinkId("video"), playerMediaLinkId.value)
            assertNull(player.queue)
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
            button("Close player").click()
            waitUntil { root.all(".as-music-bar").isEmpty() }
            assertNull(player.queue)
        }

    @Test
    fun theQueuePlaysTheChosenTrack() =
        runTest {
            show {}
            player.play(tracks)
            awaitPlay(1)
            waitUntil { root.all(".as-music-bar").isNotEmpty() }
            button("Queue").click()
            waitUntil { root.all(".as-music-queue [aria-current]").isNotEmpty() }
            assertEquals("Play Song a, Artist", root.all(".as-music-queue [aria-current]").single().getAttribute("aria-label"))
            button("Play Song c, Artist").click()
            assertEquals("Song c", player.queue?.current?.title)
            assertNull(player.queue?.next)
            waitUntil { root.all("[aria-label='Hide queue']").isNotEmpty() }
            button("Hide queue").click()
            waitUntil { root.all(".as-music-queue").isEmpty() }
            assertTrue(root.all(".as-music-queue").isEmpty())
        }

    @Test
    fun theExpandedPlayerKeepsTheSamePlaybackSession() =
        runTest {
            ignoreSources()
            show {}
            player.play(tracks)
            awaitPlay(1)
            waitUntil { root.all(".as-music-bar").isNotEmpty() }
            button("Expand player").click()
            waitUntil { root.all(".as-stage").isNotEmpty() }
            assertEquals(tracks.first().title, root.all(".as-stage h2").single().textContent)
            root.all(".as-stage [aria-label='Queue']").single().click()
            waitUntil { root.all(".as-music-queue").isNotEmpty() }
            button("Close").click()
            waitUntil { root.all(".as-music-panel").isEmpty() }
            button("Visualizer settings").click()
            waitUntil { root.all(".as-stage-settings select").size >= 3 }
            button("Close").click()
            waitUntil { root.all(".as-music-panel").isEmpty() }
            if (document.createElement("canvas").asDynamic().getContext("webgl") != null) {
                button("Fullscreen visualizer").click()
                waitUntil { root.all(".as-stage.is-full").isNotEmpty() }
                button("Close visualizer").click()
            }
            waitUntil { root.all(".as-stage.is-visual").isEmpty() }
            button("Collapse player").click()
            waitUntil { root.all(".as-stage").isEmpty() }
            assertTrue(player.isPlaying)
            assertEquals(1, plays)
        }

    @Test
    fun onePanelIsShownUntilEscape() =
        runTest {
            show {}
            player.play(tracks)
            awaitPlay(1)
            waitUntil { root.all(".as-music-bar").isNotEmpty() }
            button("Lyrics").click()
            waitUntil { root.all(".as-music-lyrics").isNotEmpty() }
            button("Queue").click()
            waitUntil { root.all(".as-music-queue").isNotEmpty() }
            assertTrue(root.all(".as-music-lyrics").isEmpty())
            assertEquals("Queue", root.all(".as-music-panel h2").single().textContent)
            assertTrue(button("Hide queue").classList.contains("active"))

            button("Close").focus()
            document.activeElement!!.dispatchEvent(KeyboardEvent("keydown", KeyboardEventInit(key = "Escape", bubbles = true)))
            waitUntil { root.all(".as-music-panel").isEmpty() }
            assertTrue(root.all(".as-music-panel").isEmpty())
            assertEquals(button("Queue"), document.activeElement)
        }

    @Test
    fun theBarIsFullAtTheEnd() =
        runTest {
            ignoreSources()
            show {}
            player.play(listOf(tracks[0].copy(duration = 183.2.seconds)))
            awaitPlay(1)
            waitUntil { root.all(".as-music-seek").isNotEmpty() }
            js("Object").defineProperty(audio, "ended", js("({ value: true, configurable: true })"))
            audio.playTo(183.0)
            assertEquals(183.2.seconds, player.shownPosition)
            val bar = root.querySelector(".as-music-seek") as HTMLInputElement
            waitUntil { bar.value == "184" }
            assertEquals("184", bar.value)
            assertEquals("184", bar.max)
        }

    @Test
    fun theVolumeIsKept() =
        runTest {
            localStorage.clear()
            player.play(tracks)
            awaitPlay(1)
            player.changeVolume(StoredVolume(0.5f, isMuted = true))
            assertEquals(0.5, audio.volume, absoluteTolerance = 0.001)
            assertTrue(audio.muted)
            assertEquals(player.volume, StoredVolume.load())
            localStorage.clear()
        }

    @Test
    fun aLibraryListsItsAlbums() =
        runTest {
            val library = Library(LibraryId("music"), MediaKind.MUSIC, "Music")
            server.bodies["/api/music/library/music/albums"] = json.encodeToString(MusicAlbumsResponse(listOf(album), 1))
            show { MusicLibraryScreen(library) }
            waitUntil { root.querySelector("a[href*='/album/album']") != null }
            assertTrue(root.querySelector("a[href*='/album/album']") != null)
            assertEquals("1 album", root.querySelector(".as-page-count")?.textContent)
            assertTrue(root.all("button").none { "Watched" in it.textContent.orEmpty() })
        }

    @Test
    fun aBookContinuesInItsFileAndChangesItsSpeed() =
        runTest {
            server.bodies["/api/audiobooks/book"] = json.encodeToString(book)
            show {}
            player.continueBook(MetadataId("book"), onFailure = { error("Not loaded") })
            awaitPlay(1)
            assertEquals(MediaLinkId("two"), player.queue?.current?.mediaLinkId)
            // The last time was long ago.
            assertEquals(70.minutes - 10.seconds, player.shownPosition)
            waitUntil { "Second" in root.querySelector(".as-music-bar")?.textContent.orEmpty() }
            assertTrue("Second" in root.querySelector(".as-music-bar")?.textContent.orEmpty())

            player.chooseSpeed(1.5f)
            waitUntil { "PUT /api/audiobooks/book/state" in server.requests }
            assertTrue("PUT /api/audiobooks/book/state" in server.requests)
            assertEquals(1.5, audio.playbackRate)

            button("Previous chapter").click()
            assertEquals(60.minutes, player.shownPosition)
            player.previousChapter()
            assertEquals(ZERO, player.shownPosition)
            assertEquals(MediaLinkId("one"), player.queue?.current?.mediaLinkId)
            assertEquals(1.5f, player.book?.speed)
        }

    @Test
    fun aTrackThatWasAddedIsPreparedInstead() =
        runTest {
            prepareSecondTrack()
            player.playNext(listOf(tracks[2]))
            waitUntil { decks[1].oncanplay != null }
            decks[1].dispatchEvent(Event("canplay"))
            audio.playTo(179.99)
            waitUntil { player.queue?.current?.title == "Song c" }
            assertEquals("Song c", player.queue?.current?.title)
            assertEquals(listOf("Song b", "Song c"), player.queue?.upcoming?.map { it.value.title })
        }

    @Test
    fun addingToTheEndKeepsThePreparedTrack() =
        runTest {
            prepareSecondTrack()
            val sessions = server.requests.count { "/api/ws/stream/" in it }
            player.addToQueue(listOf(tracks[0]))
            audio.playTo(179.99)
            waitUntil { player.queue?.current?.title == "Song b" }
            assertEquals(listOf("Song c", "Song a"), player.queue?.upcoming?.map { it.value.title })
            assertEquals(sessions, server.requests.count { "/api/ws/stream/" in it })
        }

    @Test
    fun theQueueIsRestoredPausedForItsUser() =
        runTest {
            ignoreSources()
            player.addToQueue(tracks)
            awaitPlay(1)
            player.next()
            awaitPlay(2)
            audio.playTo(100.0)
            val sessions = server.requests.count { "/api/ws/stream/" in it }

            val restored = MusicPlayer(server.client)
            assertEquals("Song b", restored.queue?.current?.title)
            assertEquals(100.seconds, restored.shownPosition)
            assertEquals(3.minutes, restored.shownDuration)
            assertFalse(restored.isPlaying)
            assertTrue(restored.isRestored)
            settle()
            assertEquals(1, decks.size)
            assertEquals(sessions, server.requests.count { "/api/ws/stream/" in it })

            player.stop()
            assertNull(MusicPlayer(server.client).queue)
            restored.togglePlaying()
            awaitPlay(3)
            assertFalse(restored.isRestored)
            assertEquals(100.seconds, restored.shownPosition)

            server.session.writeUser(UserPublic(UserId("other"), "other", "Other"))
            waitUntil { restored.queue == null }
            assertNull(restored.queue)
            assertNull(MusicPlayer(server.client).queue)
        }

    @Test
    fun theQueueIsChangedInItsPanel() =
        runTest {
            ignoreSources()
            show { AlbumScreen(AlbumScreenModel(MusicState.Loaded(MusicAlbumResponse(album, tracks)))) }
            waitUntil { root.all(".as-music-row").size == 3 }
            player.play(tracks)
            waitUntil { root.all(".as-music-bar").isNotEmpty() }

            suspend fun choose(
                button: HTMLElement,
                entry: String,
            ) {
                button.click()
                waitUntil { root.all("[role=menuitem]").isNotEmpty() }
                root.all("[role=menuitem]").single { it.textContent == entry }.click()
                waitUntil { root.all("[role=menuitem]").isEmpty() }
            }

            fun titles() = root.all(".as-music-queue .as-music-title").map { it.textContent }

            fun menuOf(title: String): HTMLElement {
                val buttons = root.all(".as-music-queue button")
                return buttons.last { it.getAttribute("aria-label") == "More options for $title" }
            }

            choose(button("More options for Song a"), "Add to queue")
            button("Queue").click()
            waitUntil { titles().size == 4 }
            assertEquals(listOf<String?>("Song a", "Song b", "Song c", "Song a"), titles())
            choose(menuOf("Song a"), "Play next")
            waitUntil { titles()[1] == "Song a" }
            settle()
            assertEquals(listOf<String?>("Song a", "Song a", "Song b", "Song c"), titles())
            assertEquals(root.all(".as-music-queue li")[1], document.activeElement?.parentElement)
            choose(menuOf("Song b"), "Remove from queue")
            waitUntil { titles().size == 3 }
            assertEquals(listOf<String?>("Song a", "Song a", "Song c"), titles())
            root.all(".as-music-queue .as-music-row").last().click()
            waitUntil { "This is the last track" in root.querySelector(".as-music-queue")?.textContent.orEmpty() }
            assertEquals("Song c", player.queue?.current?.title)
            assertTrue("This is the last track" in root.querySelector(".as-music-queue")?.textContent.orEmpty())
        }
}
