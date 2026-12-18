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
package anystream.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.sp
import anystream.models.MediaLinkId
import anystream.models.MetadataId
import anystream.models.TrackPreferences
import anystream.models.UserId
import anystream.models.UserPublic
import anystream.models.api.MusicAlbum
import anystream.models.api.MusicAlbumResponse
import anystream.models.api.MusicTrack
import anystream.models.api.Profile
import anystream.presentation.app.LinkPrompt
import anystream.presentation.home.HomeSection
import anystream.presentation.music.AlbumScreenModel
import anystream.presentation.music.MusicState
import anystream.presentation.profile.PinPrompt
import anystream.presentation.profile.ProfilesScreenModel
import anystream.presentation.settings.PlaybackSettingsScreenModel
import anystream.ui.components.LinkPromptDialog
import anystream.ui.home.HomeScreen
import anystream.ui.media.MediaScreen
import anystream.ui.music.AlbumScreen
import anystream.ui.profile.ProfilesScreen
import anystream.ui.settings.PlaybackSettingsScreen
import anystream.ui.util.pausesWithKey
import anystream.ui.video.CLOSE_PLAYER
import anystream.ui.video.PLAYBACK_OPTIONS
import anystream.ui.video.PlayerScreenFixture
import io.kotest.core.spec.style.FunSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.floats.shouldBeGreaterThanOrEqual
import io.kotest.matchers.floats.shouldBeLessThanOrEqual
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldStartWith
import kotlinx.coroutines.flow.emptyFlow
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

private fun profile(name: String) = Profile(UserPublic(UserId(name), name, name), hasPin = true)

/** What is only noticed from the sofa. */
class RemoteControlTest :
    FunSpec({
        fun ScreenFixture.leftOfFocus() = focusedNode.shouldNotBeNull().boundsInRoot.left

        test("a row moves below the focused card") {
            ScreenFixture { HomeScreen(homeModel, {}, {}, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionRight, times = 4)
                val left = screen.leftOfFocus()
                repeat(3) {
                    screen.press(Key.DirectionRight)
                    (screen.leftOfFocus() - left) shouldBeLessThanOrEqual 1f
                    (left - screen.leftOfFocus()) shouldBeLessThanOrEqual 1f
                }
                screen.press(Key.DirectionLeft, times = 7)
                screen.focused shouldStartWith "Watching 1"
            }
        }

        fun homeAndMovie(model: () -> List<HomeSection>) =
            ScreenFixture(
                screens = mapOf(
                    "home" to { HomeScreen(homeModel.copy(sections = model()), {}, {}, {}, emptyFlow()) },
                    "movie" to { MediaScreen(movieModel, {}, {}, {}, {}) },
                ),
            )

        test("the focus follows a title that moved to the start while it was watched") {
            var sections by mutableStateOf(homeModel.sections)
            homeAndMovie { sections }.use { screen ->
                screen.press(Key.DirectionRight, times = 7)
                screen.focused shouldStartWith "Watching 8"
                screen.open("movie")
                val watching = sections.first()
                val watched = watching.cards[7]
                sections = listOf(watching.copy(cards = listOf(watched) + (watching.cards - watched))) + sections.drop(1)
                screen.open("home")
                screen.focused shouldStartWith "Watching 8"
                screen.press(Key.DirectionRight)
                screen.focused shouldStartWith "Watching 1"
            }
        }

        test("the focus stays in the row of a title that is gone") {
            var sections by mutableStateOf(homeModel.sections)
            homeAndMovie { sections }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Film"
                val focused = screen.focused
                screen.open("movie")
                val films = sections[1]
                sections = listOf(sections[0], films.copy(cards = films.cards.filter { it.title != focused }), sections[2])
                screen.open("home")
                screen.focused shouldStartWith "Film"
            }
        }

        test("the play key plays a title without opening it") {
            val played = mutableListOf<MediaLinkId>()
            val opened = mutableListOf<String>()
            ScreenFixture { HomeScreen(homeModel, { opened += it.value }, { played += it }, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.MediaPlayPause)
                played shouldBe listOf(MediaLinkId("Watching 1"))
                screen.press(Key.DirectionDown)
                val film = screen.focused.shouldNotBeNull()
                screen.press(Key.MediaPlay)
                played.last() shouldBe MediaLinkId(film)
                played.size shouldBe 2
                opened.shouldBeEmpty()
            }
            // The key of a keyboard belongs to what plays music.
            ScreenFixture(isTelevision = false) { HomeScreen(homeModel, {}, { played += it }, {}, emptyFlow()) }.use { screen ->
                screen.press(Key.DirectionDown)
                screen.focused shouldStartWith "Watching 1"
                screen.press(Key.MediaPlayPause)
                played.size shouldBe 2
            }
        }

        test("the play key plays a track, but pauses music that plays") {
            val album = MusicAlbum(MetadataId("album"), "Album", MetadataId("artist"), "Artist", 2020)
            val tracks = (1..2).map {
                MusicTrack(
                    id = MetadataId("$it"),
                    title = "Track $it",
                    artist = "Artist",
                    albumId = album.id,
                    album = album.title,
                    number = it,
                    duration = 3.minutes,
                    mediaLinkId = MediaLinkId("$it"),
                )
            }
            val model = AlbumScreenModel(MusicState.Loaded(MusicAlbumResponse(album, tracks)))
            val played = mutableListOf<Int>()
            var pauses = 0
            var isPlaying by mutableStateOf(false)
            ScreenFixture {
                Box(Modifier.pausesWithKey({ pauses += 1 }.takeIf { isPlaying })) {
                    AlbumScreen(model, null, { _, index -> played += index }, {}, {}, {})
                }
            }.use { screen ->
                screen.focused shouldBe "Play"
                screen.press(Key.MediaPlayPause)
                screen.press(Key.DirectionDown, times = 2)
                screen.press(Key.MediaPlayPause)
                played shouldBe listOf(0, 1)
                isPlaying = true
                screen.advance(100.milliseconds)
                screen.press(Key.MediaPlayPause)
                pauses shouldBe 1
                screen.press(Key.MediaPlay)
                played shouldBe listOf(0, 1, 1)
            }
        }

        test("details without anything to play or mark start at the menu") {
            val model = movieModel.copy(play = null, onStartOver = null, onSetWatched = null, isInWatchlist = null)
            ScreenFixture { MediaScreen(model, {}, {}, {}, {}) }.use { it.focused shouldBe "More" }
        }

        test("a setting keeps the focus while it is saved, and can't be changed meanwhile") {
            var isSaving by mutableStateOf(false)
            ScreenFixture(hasTabs = false) {
                PlaybackSettingsScreen(PlaybackSettingsScreenModel.Loaded(TrackPreferences(), isSaving, false) {}, {})
            }.use { screen ->
                screen.press(Key.DirectionDown, times = 2)
                val setting = screen.focused.shouldNotBeNull()
                isSaving = true
                screen.advance(500.milliseconds)
                screen.focused shouldBe setting
                screen.press(Key.DirectionCenter)
                screen.names shouldNotContain "Cancel"
                isSaving = false
                screen.advance(500.milliseconds)
                screen.press(Key.DirectionCenter)
                screen.names shouldContain "Cancel"
            }
        }

        test("profiles start at the first one when the current one isn't among them") {
            val selected = mutableListOf<String>()
            val model = ProfilesScreenModel.Loaded(
                listOf(profile("Lea"), profile("Tom")),
                UserId("other"),
                onSelect = { selected += it.user.displayName },
            )
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                screen.press(Key.DirectionCenter)
                selected shouldBe listOf("Lea")
            }
        }

        test("a wrong PIN leads back to its field") {
            val tom = profile("Tom")
            val entered = mutableListOf<String>()
            var model by mutableStateOf(
                ProfilesScreenModel.Loaded(listOf(tom), tom.user.id, pinPrompt = PinPrompt(tom, onConfirm = { entered += it })),
            )
            ScreenFixture { ProfilesScreen(model, {}) }.use { screen ->
                fun fail() {
                    screen.press(Key.DirectionCenter)
                    screen.fields
                        .single()
                        .config[SemanticsActions.SetText]
                        .action!!(AnnotatedString("1234"))
                    screen.advance(100.milliseconds)
                    screen.press(Key.DirectionDown)
                    if (screen.focused != "Switch") screen.press(Key.DirectionRight)
                    screen.focused shouldBe "Switch"
                    screen.press(Key.DirectionCenter)
                    model = model.copy(isSwitching = true)
                    screen.advance(500.milliseconds)
                    model = model.copy(isSwitching = false, pinPrompt = model.pinPrompt?.copy(error = "The PIN is wrong."))
                    screen.advance(500.milliseconds)
                    (SemanticsProperties.EditableText in screen.focusedNode.shouldNotBeNull().config) shouldBe true
                }
                // The message is the same the second time.
                repeat(2) { fail() }
                entered shouldBe listOf("1234", "1234")
            }
        }

        test("the question about a link has the focus again when signing out has failed") {
            var isSigningOut by mutableStateOf(false)
            ScreenFixture {
                LinkPromptDialog(
                    LinkPrompt(
                        server = "https://other.local",
                        currentServer = "https://test.local",
                        onSwitchServer = {},
                        onOpenHere = {},
                        onDismiss = {},
                        isSigningOut = isSigningOut,
                    ),
                )
            }.use { screen ->
                screen.focused shouldBe "Cancel"
                isSigningOut = true
                screen.advance(500.milliseconds)
                isSigningOut = false
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Cancel"
            }
        }

        test("text is large enough for the distance of a TV, and smaller elsewhere") {
            fun typography(isTelevision: Boolean): Typography {
                var typography: Typography? = null
                ScreenFixture(isTelevision = isTelevision) { typography = MaterialTheme.typography }.close()
                return typography.shouldNotBeNull()
            }

            fun Typography.small() = listOf(bodySmall, labelMedium, titleSmall, bodyMedium, titleMedium).map { it.fontSize }
            typography(isTelevision = true).small() shouldBe listOf(15.sp, 14.sp, 16.sp, 16.sp, 17.sp)
            typography(isTelevision = false).small() shouldBe listOf(13.sp, 12.sp, 14.sp, 14.sp, 15.sp)
        }

        test("the keys for captions and stop work in the player, whose controls keep away from the edges") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.press(Key.Captions)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Normal"
                screen.press(Key.Back)
                screen.advance(1.seconds)
                screen.focused shouldBe "Pause"
                screen.boundsOf(CLOSE_PLAYER).left shouldBeGreaterThanOrEqual 48f
                screen.boundsOf(PLAYBACK_OPTIONS).right shouldBeLessThanOrEqual 912f
                screen.closes shouldBe 0
                screen.press(Key.MediaStop)
                screen.closes shouldBe 1
            }
        }

        test("options that a key opened over the picture lead back to the picture") {
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540).use { screen ->
                screen.advance(6.seconds)
                screen.press(Key.Captions)
                screen.advance(500.milliseconds)
                screen.focused shouldBe "Normal"
                screen.press(Key.Back)
                screen.advance(500.milliseconds)
                screen.areControlsVisible shouldBe false
                // The controls appear, but the arrows still seek.
                screen.press(Key.MediaPause)
                screen.advance(500.milliseconds)
                screen.areControlsVisible shouldBe true
                screen.press(Key.DirectionRight)
                screen.advance(1.seconds)
                screen.player.seeks shouldBe listOf(10.minutes + 10.seconds)
            }
        }

        test("another title that is up next is played with the arrows and OK") {
            val others = listOf(card("Other 1"), card("Other 2"))
            PlayerScreenFixture(isTelevision = true, width = 960, height = 540, continueWatching = others).use { screen ->
                screen.player.seekTo(37.minutes)
                screen.advance(1.seconds)
                screen.press(Key.DirectionDown)
                screen.advance(500.milliseconds)
                val other = screen.focused.shouldNotBeNull()
                other shouldStartWith "Other"
                screen.press(Key.DirectionCenter)
                screen.playedOthers shouldBe listOf(MediaLinkId(other))
            }
        }
    })
