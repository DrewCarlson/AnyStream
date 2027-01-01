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
package anystream.ui.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import anystream.client.AnyStreamClient
import anystream.client.SessionManager
import anystream.models.Lyrics
import anystream.models.LyricsLine
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.api.Audiobook
import anystream.models.api.AudiobookChapter
import anystream.models.api.AudiobookPart
import anystream.models.api.AudiobookResponse
import anystream.models.api.MusicTrack
import anystream.presentation.music.AddToMusicPlaylistModel
import anystream.presentation.music.LyricsState
import anystream.presentation.music.RelatedTracks
import anystream.ui.ScreenFixture
import anystream.ui.music.visualizer.DANCE_SCENE
import anystream.ui.video.StubPlayerHandle
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldContainAll
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeLessThan
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.plugins.websocket.WebSockets
import kotlinx.coroutines.Dispatchers
import kotlin.time.Duration.Companion.ZERO
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val tracks = listOf("First", "Second", "Third").map {
    MusicTrack(MetadataId(it), it, "Artist", MetadataId("album"), "Album", mediaLinkId = MediaLinkId(it))
}

private val book = AudiobookResponse(
    book = Audiobook(MetadataId("book"), "Book", duration = 60.minutes, addedAt = Instant.fromEpochSeconds(0)),
    parts = listOf(AudiobookPart(MediaLinkId("part"), ZERO, 60.minutes)),
    chapters = listOf(AudiobookChapter("Beginning", ZERO, 30.minutes), AudiobookChapter("Ending", 30.minutes, 30.minutes)),
    speed = 1f,
)

/** A window with room for a navigation below the bar. */
private class SheetFixture(
    val width: Int = 400,
    val height: Int = 800,
) : AutoCloseable {
    val sheet = MusicSheetState()

    /** On the screen behind the player. */
    var clicks = 0
    val opened = mutableListOf<MetadataId>()
    val player = MusicPlayer(
        client = AnyStreamClient(
            serverUrl = "http://localhost",
            httpClient = HttpClient { install(WebSockets) },
            sessionManager = SessionManager(NoStorage),
            dataStore = NoStorage,
        ),
        dispatcher = Dispatchers.Unconfined,
        createPlayer = { StubPlayerHandle() },
    )
    val screen by lazy {
        ScreenFixture(
            width = width,
            height = height,
            isTelevision = false,
            hasTabs = false,
            screens = mapOf(
                "music" to {
                    val state by player.state.collectAsState()
                    Box(Modifier.fillMaxSize()) {
                        Spacer(Modifier.fillMaxSize().clickable { clicks += 1 })
                        Spacer(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 80.dp)
                                .fillMaxWidth()
                                .height(MUSIC_BAR_HEIGHT)
                                .onGloballyPositioned(sheet::placeBar),
                        )
                        state?.let { MusicSheet(sheet, player, it, AddToMusicPlaylistModel(), opened::add, opened::add) }
                    }
                },
            ),
        )
    }
    val title get() = player.state.value
        ?.queue
        ?.current
        ?.title
    val inBar get() = Offset(width / 2f, height - 110f)
    val inCover get() = Offset(width / 2f, 250f)

    override fun close() = screen.close()
}

class MusicSheetTest :
    FunSpec({
        test("tapping the expanded art toggles visuals and holding the scene opens its settings") {
            SheetFixture().use {
                it.player.play(tracks)
                val screen = it.screen
                screen.click("First")
                screen.swipe(it.inCover, it.inCover, 40.milliseconds)
                screen.names shouldContain "Visualizer"
                screen.swipe(it.inCover, it.inCover, 750.milliseconds)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Visualizer settings"
                screen.click("Next scene")
                screen.names shouldContain "Silk in Motion"
                screen.click("Next scene")
                screen.names shouldContain "Moon jellies"
                screen.click("Next color")
                screen.names shouldContain "Ember"
                screen.goBack()
                screen.swipe(it.inCover, it.inCover, 40.milliseconds)
                screen.names shouldContain "Album art"
                screen.swipe(it.inCover, it.inCover, 750.milliseconds)
                screen.names shouldNotContain "Visualizer settings"
                it.title shouldBe "First"
            }
        }

        test("mobile visualizers fill the window and return to the expanded player on back or tap") {
            SheetFixture().use {
                it.player.play(tracks)
                val screen = it.screen
                screen.click("First")
                screen.names shouldNotContain "Full screen"
                screen.swipe(it.inCover, it.inCover, 40.milliseconds)
                screen.click("Full screen")
                screen.advance(500.milliseconds)
                screen.boundsOf("Visualizer") shouldBe Rect(0f, 0f, it.width.toFloat(), it.height.toFloat())
                screen.names shouldContain "Exit full screen"
                screen.swipe(it.inCover, it.inCover, 750.milliseconds)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Visualizer settings"
                screen.goBack()
                screen.advance(3.seconds)
                screen.names shouldNotContain "Exit full screen"
                screen.goBack()
                screen.advance(500.milliseconds)
                screen.names shouldContain "Full screen"
                screen.click("Full screen")
                screen.advance(500.milliseconds)
                screen.swipe(it.inBar, it.inBar, 40.milliseconds)
                screen.advance(500.milliseconds)
                screen.names shouldContain "Full screen"
                it.sheet.player.isOpen shouldBe true
                it.player.state.value
                    ?.isPlaying shouldBe true
            }
        }

        test("landscape visualizers expand beyond the square cover and restore it on exit") {
            SheetFixture(width = 800, height = 400).use {
                it.player.play(tracks)
                val screen = it.screen
                screen.click("First")
                val cover = screen.boundsOf("Album art")
                screen.click("Album art")
                screen.click("Full screen")
                screen.boundsOf("Visualizer") shouldBe Rect(0f, 0f, 800f, 400f)
                screen.click("Exit full screen")
                screen.boundsOf("Visualizer") shouldBe cover
            }
        }

        test("the full-screen controls fade, wake on a remote key and close without stopping playback") {
            SheetFixture().use { fixture ->
                val player = fixture.player
                player.play(tracks)
                ScreenFixture(hasTabs = false) {
                    val state by player.state.collectAsState()
                    TelevisionPlayer(player, state!!, AddToMusicPlaylistModel(), {}, {}, {})
                }.use { screen ->
                    screen.names shouldContainAll listOf("Visualizer", "Visualizer settings", "Up next", "Lyrics", "Related")
                    screen.names shouldNotContain "Full screen"
                    screen.click("Visualizer")
                    screen.click("Full screen")
                    screen.names shouldNotContain "Visualizer settings"
                    screen.names shouldContain "First"
                    screen.names shouldContain "Close visualizer"
                    screen.names shouldNotContain "Stop music"
                    screen.focused shouldBe "Pause"
                    screen.advance(2.seconds)
                    screen.press(Key.DirectionRight)
                    screen.focused shouldBe "Next track"
                    screen.press(Key.DirectionCenter)
                    screen.advance(1500.milliseconds)
                    screen.names shouldContain "Second"
                    screen.names shouldNotContain "First"
                    screen.names shouldContain "Close visualizer"
                    screen.advance(3.seconds)
                    screen.names shouldContain "Second"
                    screen.names shouldNotContain "Close visualizer"
                    screen.press(Key.DirectionCenter)
                    screen.focused shouldBe "Pause"
                    player.state.value?.isPlaying shouldBe true
                    screen.press(Key.DirectionRight, times = 3)
                    screen.focused shouldBe "Close visualizer"
                    screen.press(Key.DirectionCenter)
                    screen.names shouldContain "Visualizer"
                    screen.names shouldNotContain "Full screen"
                    player.state.value?.isPlaying shouldBe true
                    screen.click("Visualizer settings")
                    screen.press(Key.DirectionRight)
                    player.visuals.scene shouldBe DANCE_SCENE
                    screen.press(Key.DirectionRight)
                    player.visuals.scene shouldBe 0
                    screen.press(Key.DirectionDown, times = 3)
                    player.visuals.keepsScreenOn shouldBe true
                    screen.press(Key.DirectionCenter)
                    player.visuals.keepsScreenOn shouldBe false
                }
            }
        }

        test("the bar has its place above the navigation and opens the player") {
            SheetFixture().use {
                it.player.play(tracks)
                it.screen.names shouldContain "First"
                it.sheet.bar shouldBe Rect(0f, 656f, 400f, 720f)
                it.screen.names shouldNotContain "Close player"
                it.screen.click("First")
                it.sheet.player.progress shouldBe 1f
                it.screen.names shouldContainAll listOf("Close player", "Artist · Album", "Up next", "Lyrics", "Related")
                it.screen.click("Artist · Album")
                it.opened shouldBe listOf(MetadataId("album"))
                it.sheet.player.progress shouldBe 0f
            }
        }

        test("the player opens and closes with the finger") {
            SheetFixture().use {
                it.player.play(tracks)
                it.screen.swipe(it.inBar, Offset(200f, 600f))
                it.sheet.player.isOpen shouldBe false
                it.screen.swipe(it.inBar, Offset(200f, 600f), 60.milliseconds)
                it.sheet.player.isOpen shouldBe true
                it.screen.swipe(it.inCover, Offset(200f, 700f))
                it.sheet.player.isOpen shouldBe false
                it.screen.swipe(it.inBar, Offset(200f, 100f))
                it.sheet.player.progress shouldBe 1f
            }
        }

        test("the screen behind can only be touched next to the bar") {
            SheetFixture().use {
                it.player.play(tracks)
                it.screen.swipe(it.inCover, it.inCover)
                it.clicks shouldBe 1
                it.screen.swipe(it.inBar, it.inBar)
                it.clicks shouldBe 1
                it.sheet.player.isOpen shouldBe true
                it.screen.swipe(it.inCover, it.inCover)
                it.clicks shouldBe 1
            }
        }

        test("swiping the bar or the cover changes the track") {
            SheetFixture().use {
                it.player.play(tracks)
                // There is nothing before the first one.
                it.screen.swipe(Offset(100f, it.inBar.y), Offset(300f, it.inBar.y))
                it.title shouldBe "First"
                it.screen.swipe(Offset(220f, it.inBar.y), Offset(40f, it.inBar.y))
                it.title shouldBe "Second"
                it.sheet.open()
                it.screen.advance(500.milliseconds)
                it.screen.swipe(Offset(350f, 250f), Offset(50f, 250f))
                it.title shouldBe "Third"
                it.screen.swipe(Offset(50f, 250f), Offset(350f, 250f))
                it.title shouldBe "Second"
                it.screen.swipe(Offset(150f, 250f), Offset(200f, 250f))
                it.title shouldBe "Second"
                it.sheet.player.isOpen shouldBe true
            }
        }

        test("the tabs are pulled up and closed again") {
            SheetFixture().use {
                it.player.play(tracks)
                it.sheet.open()
                it.screen.advance(500.milliseconds)
                val tabs = it.screen.boundsOf("Up next").center
                it.screen.swipe(tabs, Offset(tabs.x, 300f))
                it.sheet.panel.progress shouldBe 1f
                it.screen.names shouldContainAll listOf("Queue", "3 tracks", "Back to player")
                it.screen.names shouldNotContain "Close player"
                it.screen.click("Third")
                it.title shouldBe "Third"
                val second = it.screen.boundsOf("Second").center
                it.screen.swipe(second, second + Offset(300f, 0f))
                it.player.state.value
                    ?.queue
                    ?.playOrder
                    ?.map { track -> track.title } shouldBe listOf("First", "Third")
                it.screen.click("Back to player")
                it.sheet.panel.progress shouldBe 0f
                it.sheet.player.progress shouldBe 1f
            }
        }

        test("the tabs are swiped, while tracks of the queue only move to the right") {
            SheetFixture().use {
                it.player.play(tracks)
                it.sheet.open()
                it.screen.advance(500.milliseconds)
                it.screen.click("Up next")
                val row = it.screen
                    .boundsOf("Second")
                    .center.y
                it.screen.swipe(Offset(300f, row), Offset(20f, row))
                it.sheet.tab shouldBe PlayerTab.LYRICS
                it.player.state.value
                    ?.queue
                    ?.tracks
                    ?.size shouldBe 3
                it.screen.swipe(Offset(350f, 500f), Offset(50f, 500f))
                it.sheet.tab shouldBe PlayerTab.RELATED
                it.screen.click("Up next")
                it.screen.advance(1.seconds)
                it.sheet.tab shouldBe PlayerTab.UP_NEXT
                it.screen.boundsOf("Queue").left shouldBeLessThan 100f
                it.sheet.panel.isOpen shouldBe true
            }
        }

        test("the bar and the player have a button that stops the music") {
            for (isOpen in listOf(false, true)) {
                SheetFixture().use {
                    it.player.play(tracks)
                    if (isOpen) it.sheet.open()
                    it.screen.advance(500.milliseconds)
                    it.screen.click("Stop music")
                    it.player.state.value shouldBe null
                }
            }
        }

        test("what the tabs have loaded is kept until another track plays") {
            val content = PanelContent()
            val loads = mutableListOf<String>()

            suspend fun update(id: String) {
                content.updateLyrics(MediaLinkId(id)) {
                    loads += "lyrics $id"
                    LyricsState.Loaded(Lyrics(listOf(LyricsLine(id))))
                }
                content.updateRelated(MetadataId(id)) {
                    loads += "related $id"
                    if (id == "c") RelatedTracks.Failed else RelatedTracks.Loaded(tracks)
                }
            }
            listOf("a", "a", "b", "c", "c").forEach { update(it) }
            loads shouldBe listOf("lyrics a", "related a", "lyrics b", "related b", "lyrics c", "related c", "related c")
            content.relatedOf shouldBe MetadataId("c")
        }

        test("the player opens again after a restart, unless its music is gone") {
            for (hasMusic in listOf(true, false)) {
                lateinit var sheet: MusicSheetState

                /** @param saved what the system has kept. */
                fun open(
                    hasMusic: Boolean,
                    saved: Map<String, List<Any?>>?,
                    use: () -> Unit = {},
                ): Map<String, List<Any?>> {
                    val registry = SaveableStateRegistry(saved) { true }
                    return ScreenFixture(isTelevision = false, hasTabs = false) {
                        CompositionLocalProvider(LocalSaveableStateRegistry provides registry) { sheet = rememberMusicSheetState(hasMusic) }
                    }.use {
                        use()
                        registry.performSave()
                    }
                }
                val saved = open(hasMusic = true, saved = null) {
                    sheet.open()
                    sheet.openTab(PlayerTab.CHAPTERS)
                }
                open(hasMusic, saved)
                sheet.player.isOpen shouldBe hasMusic
                sheet.panel.isOpen shouldBe hasMusic
                sheet.player.progress shouldBe if (hasMusic) 1f else 0f
            }
        }

        test("a book has its chapters, speed and sleep timer in every window") {
            for ((width, height) in listOf(400 to 800, 320 to 568, 800 to 360, 1280 to 800, 800 to 1280)) {
                SheetFixture(width, height).use {
                    it.player.playBook(book, ZERO)
                    it.sheet.open()
                    it.screen.advance(500.milliseconds)
                    it.screen.names shouldContainAll listOf("Open audiobook", "Next chapter", "Close player", "Chapters", "Sleep timer")
                    it.screen.names shouldNotContain "Up next"
                    // The large button is above the tabs, also in a small window.
                    it.screen.boundsOf("Pause").bottom shouldBeLessThan it.screen.boundsOf("Chapters").top
                    it.screen.click("Chapters")
                    it.screen.names shouldContain "Ending"
                }
            }
        }
    })
